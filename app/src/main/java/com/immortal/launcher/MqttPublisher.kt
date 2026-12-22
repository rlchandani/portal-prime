/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import java.net.Inet4Address
import java.net.NetworkInterface
import org.json.JSONArray
import org.json.JSONObject

/** Live status string for the settings screen (mirrors MultiRoomStatus). */
object MqttStatus {
  @Volatile var text: String = ""
}

/**
 * The presence entity's `source` attribute: `portal` is Meta's camera-based detector, `proxy` the
 * dream/sleep/touch inference, `screen` the "is the panel on" guess used while neither has an answer.
 */
internal fun mqttPresenceSource(st: PresenceState): String =
    when {
      st.presence == Presence.UNKNOWN -> "screen"
      st.source == PresenceSource.PORTAL -> "portal"
      else -> "proxy"
    }

/**
 * Publishes this Portal to Home Assistant over MQTT Discovery, reusing the state immortal
 * already holds: [PresenceHub] (presence + screen), [NowPlayingHub] (media), the battery
 * broadcast, and [ScreenControl] for the one command we can honour. Owns a worker thread
 * with a connect → publish → read loop and a fixed-interval reconnect, like
 * [SnapcastControlClient].
 *
 * Topic layout (id = [MqttConfig.deviceId]):
 *  - discovery  `homeassistant/<component>/immortal_<id>/<obj>/config`  (retained)
 *  - state      `immortal/<id>/<obj>/state`                            (retained)
 *  - command    `immortal/<id>/<obj>/set`
 *  - availability `immortal/<id>/availability`  (LWT: offline / online)
 */
class MqttPublisher(private val appContext: Context) {
  @Volatile private var running = false
  private var worker: Thread? = null
  @Volatile private var client: MqttClient? = null
  /** The connection being made or in use, and the settings it was made with. Guarded by [lifecycle]. */
  private var link: MqttClient? = null
  private var endpoint: MqttEndpoint? = null
  private val lifecycle = Any() // orders "stopped" against "connected"
  @Volatile private var hasBattery = false
  private val main = Handler(Looper.getMainLooper())

  private val id = MqttConfig.deviceId(appContext)
  private val base = "immortal/$id"

  /** Every state write goes through here: most of its callers are on the main thread. */
  private val outbox = MqttOutbox { Log.w(TAG, "publish failed: $it") }

  /** The entities behind the "Extra sensors and volume" setting; idle while it is off. */
  private val extras =
      MqttExtras(appContext, outbox, main) { entity, value ->
        client?.publish(MqttExtraEntities.stateTopic(entity, id), value, retain = true)
      }

  /** Extra entities cleared on [client], not yet proven to have reached the broker. Outbox only. */
  private class PendingClear(val client: MqttClient, val ping: Long, val keys: Set<String>)
  private var pendingClear: PendingClear? = null

  private val presenceListener = PresenceHub.Listener { st -> outbox.send { publishPresence(st) } }
  private val nowPlayingListener = NowPlayingHub.Listener { st -> outbox.send { publishMedia(st) } }
  private var batteryReceiver: BroadcastReceiver? = null
  private var screenReceiver: BroadcastReceiver? = null

  fun start() {
    if (running) return
    running = true
    worker = Thread { loop() }.apply {
      isDaemon = true
      name = "mqtt-publisher"
      start()
    }
  }

  /**
   * Stop publishing. When [clearDiscovery] is true (a deliberate disable, not a transient
   * service kill), first remove this device's entities from HA by publishing empty retained
   * configs — otherwise HA would keep showing the Portal forever as "unavailable".
   */
  fun stop(removeFromHa: Boolean) {
    val current: MqttClient?
    val c: MqttClient?
    synchronized(lifecycle) {
      running = false
      current = link
      c = client // the read loop hasn't torn it down yet
      client = null
    }
    Log.i(TAG, "stop(removeFromHa=$removeFromHa) connected=${c != null}")
    detach()
    if (removeFromHa && c != null) {
      // stop() runs on the main thread (Service.onDestroy). Queued last on the outbox, the removal
      // can't be overtaken by a state update. Block briefly so it reaches the broker; onDestroy's
      // ANR budget is generous.
      outbox.finish(TEARDOWN_WAIT_MS) { removeEntities(c) }
    } else {
      outbox.finish(0L) {}
    }
    // Never queued: behind a write stuck on a dead link it would wait as long as that write.
    current?.let(::closeNow)
    worker?.interrupt()
    worker = null
    MqttStatus.text = "Off"
  }

  /**
   * Settings were applied while running. Starting a running service only re-enters `onStartCommand`,
   * so without this a new broker address or login waited for the old connection to drop by itself.
   */
  fun reconcile() {
    val wanted = MqttEndpoint.load(appContext)
    // Between attempts there is no link: the loop reads fresh settings on the next one.
    val (current, made) = synchronized(lifecycle) { (link ?: return) to endpoint }
    if (made != wanted) closeNow(current) // connecting or connected: the loop starts over
    else if (extras.running != MqttConfig.extraEntities(appContext)) {
      outbox.send { if (client === current) syncExtras(current) }
    }
  }

  /** Close off the main thread (a TLS close may write), without waiting for anything queued. */
  private fun closeNow(c: MqttClient) {
    Thread({ c.close() }, "mqtt-close").apply { isDaemon = true }.start()
  }

  /**
   * MQTT was switched off: empty retained configs make HA drop the entities rather than leave them
   * "unavailable". Extra entities are forgotten only once the broker has answered; otherwise they
   * are cleared at the next connection.
   */
  private fun removeEntities(c: MqttClient) {
    runCatching {
          clearDiscovery(c)
          // The clean DISCONNECT below suppresses the last will, so say it ourselves.
          c.publish("$base/availability", "offline", retain = true)
          val delivered = c.awaitPong(c.ping(), TEARDOWN_CONFIRM_MS)
          if (delivered && MqttConfig.publishedExtras(appContext).isNotEmpty()) {
            MqttConfig.setPublishedExtras(appContext, emptySet())
          }
          c.disconnect()
          Log.i(TAG, "teardown: cleared ${allEntities.size} entity configs, confirmed=$delivered")
        }
        .onFailure { Log.w(TAG, "teardown clear failed", it) }
  }

  // --- connection lifecycle ---------------------------------------------------

  private fun loop() {
    while (running) {
      val target = MqttEndpoint.load(appContext)
      val host = target.host
      if (host.isBlank()) {
        MqttStatus.text = "No broker set"
        sleep(BACKOFF_MS)
        continue
      }
      val c =
          MqttClient(
              host = host,
              port = target.port,
              clientId = "immortal-$id",
              username = target.username,
              password = target.password,
              will = MqttClient.Will("$base/availability", "offline", retain = true),
              tls = if (target.useTls) MqttClient.Tls(validateCert = target.validateCert) else null,
          )
      if (!begin(c, target)) break
      MqttStatus.text = "Connecting to $host…"
      val ok = runCatching { c.connect(KEEPALIVE_SEC) }.getOrDefault(false)
      if (!ok) {
        release(c)
        // Settings changed mid-attempt: that is why it ended, so try the new ones straight away.
        if (target != MqttEndpoint.load(appContext)) continue
        MqttStatus.text = "Can't reach broker at $host"
        sleep(BACKOFF_MS)
        continue
      }
      // Switched off, or pointed at another broker, while the handshake was in flight: announcing
      // now would leave entities behind that nothing removes.
      if (target != MqttEndpoint.load(appContext) || !adopt(c)) {
        release(c)
        continue
      }
      MqttStatus.text = "Connected to $host"
      Log.i(TAG, "connected to $host:${target.port}")

      val pinger =
          Thread {
                while (running && client === c) {
                  sleep(PING_MS)
                  if (running && client === c) {
                    // A dead link fails here first. Close it so the blocked read ends and the
                    // loop reconnects, instead of waiting for the socket to notice by itself.
                    runCatching { c.ping() }.getOrElse { c.close(); return@Thread }
                    // Heartbeat: refresh live-derived state so HA stays current even if the
                    // Portal's screen on/off broadcasts are unreliable (they are, for admin
                    // sleep) — keeps the screen sensor and presence from going stale.
                    outbox.send { publishPresence(PresenceHub.current) } // and the screen with it
                    extras.refreshAudio() // sends only what a missed broadcast left stale
                  }
                }
              }
              .apply {
                isDaemon = true
                name = "mqtt-ping"
                start()
              }

      runCatching {
            hasBattery = readBatteryPresent()
            // On the outbox like everything else, so a stop() that lands now clears after it.
            outbox.send {
              runCatching { announce(c) }.onFailure { c.close(); throw it }
            }
            attach() // hub listeners + battery receiver replay current state immediately
            // Until the link closes, not until `running` drops: stop() still needs its answers, and
            // leaving early would close the socket under the removal it is sending.
            while (true) {
              val pkt = c.readPacket() ?: break
              if (pkt.type == PINGRESP) {
                val answered = c.pongReceived()
                outbox.send { confirmCleared(c, answered) }
              } else if (pkt.type == 0x30 && running) {
                val (t, p) = c.parsePublish(pkt)
                // Drop retained set-topic deliveries — both the broker's protocol-mandated
                // replay on (re)subscribe AND any future producer publish with retain=true.
                // Command topics should never be retained; if one is, dropping it avoids
                // replaying stale doorbells on every reconnect.
                val retained = (pkt.flags and 0x01) != 0
                if (retained) {
                  Log.i(TAG, "ignoring retained set-topic message: $t")
                } else {
                  handleCommand(t, String(p, Charsets.UTF_8))
                }
              }
            }
          }
          .onFailure { if (running) Log.w(TAG, "connection ended: ${it.message}") }

      release(c)
      detach()
      pinger.interrupt()
      if (running) {
        MqttStatus.text = "Reconnecting…"
        sleep(BACKOFF_MS)
      }
    }
    MqttStatus.text = "Off"
  }

  /** Register [c] before it connects, so stop() and reconcile() can abort the attempt. */
  private fun begin(c: MqttClient, target: MqttEndpoint): Boolean =
      synchronized(lifecycle) {
        if (running) {
          link = c
          endpoint = target
        }
        running
      }

  /** Take [c] as the live connection, unless stop() won the race. */
  private fun adopt(c: MqttClient): Boolean =
      synchronized(lifecycle) {
        if (running) client = c
        running
      }

  private fun release(c: MqttClient) {
    synchronized(lifecycle) {
      if (client === c) client = null
      if (link === c) link = null
    }
    runCatching { c.close() }
  }

  private fun announce(c: MqttClient) {
    publishDiscovery(c)
    syncExtras(c)
    c.publish("$base/availability", "online", retain = true)
    c.subscribe("$base/+/set")
  }

  /** Bring the extra entities on the broker in line with the setting. Runs on the outbox. */
  private fun syncExtras(c: MqttClient) {
    val on = MqttConfig.extraEntities(appContext)
    val before = MqttConfig.publishedExtras(appContext)
    pendingClear = null // whatever it was about is decided again below
    if (!on) extras.stop() // first, so no late value brings a cleared topic back
    val plan = MqttExtraEntities.plan(on, if (on) extras.available() else emptySet(), before)
    val keep = plan.publish.map { it.key }.toSet()
    // Remember before sending: a crash half way must still leave a trail to clean up.
    if (!before.containsAll(keep)) MqttConfig.setPublishedExtras(appContext, before + keep)
    if (plan.publish.isNotEmpty()) {
      val device = device()
      val maxVolume = extras.maxVolume()
      plan.publish.forEach {
        c.publish(MqttExtraEntities.configTopic(it, id),
            MqttExtraEntities.config(it, id, device, maxVolume).toString(), retain = true)
      }
    }
    if (plan.clear.isNotEmpty()) {
      // A write into a dead link succeeds too. Keep the record until this ping is answered; without
      // that the next connection clears them again.
      clearExtras(c, plan.clear)
      pendingClear = PendingClear(c, c.ping(), plan.clear.map { it.key }.toSet())
    }
    if (on) extras.start { client === c }
  }

  /** The broker has answered [answered] pings on [c]. Runs on the outbox. */
  private fun confirmCleared(c: MqttClient, answered: Long) {
    val done = pendingClear?.takeIf { it.client === c && answered >= it.ping } ?: return
    pendingClear = null
    MqttConfig.setPublishedExtras(appContext, MqttConfig.publishedExtras(appContext) - done.keys)
  }

  /** Drop the entity from HA, then its last value from the broker. */
  private fun clearExtras(c: MqttClient, entities: List<MqttExtra>) =
      entities.forEach {
        c.publish(MqttExtraEntities.configTopic(it, id), "", retain = true)
        c.publish(MqttExtraEntities.stateTopic(it, id), "", retain = true)
      }

  private fun attach() {
    // Each addListener replays current state immediately, so this also does the initial publish.
    PresenceHub.addListener(presenceListener)
    NowPlayingHub.addListener(nowPlayingListener)
    val r =
        object : BroadcastReceiver() {
          override fun onReceive(c: Context, i: Intent) = outbox.send { publishBattery(i) }
        }
    batteryReceiver = r
    // Registering for a sticky broadcast returns the current battery intent — publish it now.
    val sticky = appContext.registerReceiver(r, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
    sticky?.let { outbox.send { publishBattery(it) } }
    // Keep the screen switch state accurate as the display turns on/off (PresenceHub's
    // screen field can lag; the system broadcast is immediate).
    val sr =
        object : BroadcastReceiver() {
          override fun onReceive(c: Context, i: Intent) = outbox.send { publishScreen() }
        }
    screenReceiver = sr
    appContext.registerReceiver(
        sr,
        IntentFilter().apply {
          addAction(Intent.ACTION_SCREEN_ON)
          addAction(Intent.ACTION_SCREEN_OFF)
        })
    outbox.send {
      publishScreen()
      publishIp()
    }
  }

  private fun detach() {
    extras.stop()
    runCatching { PresenceHub.removeListener(presenceListener) }
    runCatching { NowPlayingHub.removeListener(nowPlayingListener) }
    batteryReceiver?.let { r -> runCatching { appContext.unregisterReceiver(r) } }
    batteryReceiver = null
    screenReceiver?.let { r -> runCatching { appContext.unregisterReceiver(r) } }
    screenReceiver = null
  }

  // --- commands (broker → device) ---------------------------------------------

  private fun handleCommand(topic: String, payload: String) {
    // topic = immortal/<id>/<obj>/set
    val obj = topic.removePrefix("$base/").removeSuffix("/set")
    Log.i(TAG, "command: $obj") // never the payload: it can be a message or a private link
    main.post {
      runCatching {
        when (obj) {
          // Optimistic switch (no state_topic), so HA reflects the command itself — we don't
          // echo state. The Portal reports the screen as "interactive" for ~10s after
          // lockNow, so reading it back here would wrongly flip the switch on then off.
          "screen_power" ->
              if (payload.trim().equals("ON", ignoreCase = true)) ScreenControl.wake(appContext)
              else ScreenControl.sleep(appContext)
          "go_home" -> PinnedAppScreensaver.navigation {
            appContext.startActivity(Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
          }
          "open" -> openTarget(payload)
          "identify" ->
              Toast.makeText(appContext, "Hearthpane · ${FleetConfig.name(appContext)}", Toast.LENGTH_LONG)
                  .show()
          "media_play_pause" -> NowPlayingHub.playPause()
          "media_next" -> NowPlayingHub.next()
          "media_previous" -> NowPlayingHub.previous()
          "notify" -> handleNotify(payload)
          // Select the pinned cover or the existing preview Activity on main. Both keep
          // screen/state interactive; explicit go_home navigation retires the owned surface.
          "screensaver" -> PinnedAppScreensaver.selectFrame {
            appContext.startActivity(Intent(appContext, PhotoFramePreviewActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
          }
          else -> if (!extras.handle(obj, payload)) Log.w(TAG, "ignored command $obj")
        }
      }.onFailure { Log.w(TAG, "command $obj failed", it) }
    }
  }

  /**
   * Open whatever Home Assistant asked for via the "Open" entity. Accepts a full URL
   * (http/https → browser, homeassistant:// → HA), an installed package name (launch it),
   * or a bare HA dashboard path like "today-home/security" (deep-linked into the HA app).
   * Reuses [ScreensaverDismiss]'s HA helpers so the behaviour matches the screensaver picker.
   */
  private fun openTarget(payload: String) {
    if (!routeTarget(payload)) return
    // Echo the last target so the text entity shows what it was set to. Only the "Open"
    // entity echoes; notify taps route via routeTarget() directly so a doorbell tap doesn't
    // rewrite this entity's retained state.
    outbox.send { client?.publish("$base/open/state", payload.trim(), retain = true) }
  }

  /**
   * Dispatch a target string without touching any entity state. Same grammar as [openTarget]
   * (full URL, installed package name, or bare HA dashboard path). Returns true when a target
   * navigation was accepted, false for blank, unroutable or rejected input. An admitted
   * timeout remains accepted because its launch may still complete on main.
   */
  private fun routeTarget(payload: String): Boolean {
    val t = payload.trim()
    if (t.isBlank()) return false
    val pm = appContext.packageManager
    val intent = when {
      t.startsWith("http://") || t.startsWith("https://") || t.startsWith("homeassistant://") ->
          Intent(Intent.ACTION_VIEW, Uri.parse(t))
      else -> pm.getLaunchIntentForPackage(t) ?: run {
        val pkg = ScreensaverDismiss.installedHaPackage(appContext) ?: return false
        Intent(Intent.ACTION_VIEW, Uri.parse(ScreensaverDismiss.haDeepLink(t))).setPackage(pkg)
      }
    }
    return try {
      PinnedAppScreensaver.navigation {
        appContext.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
      }.optBoolean("ok")
    } catch (_: PinnedCommandPending) {
      Log.i(TAG, "target navigation completion unconfirmed")
      true // Accepted navigation must not be treated as a rejected command to retry.
    }
  }

  /**
   * Render a notify payload (toast + optional sound). Schema: [NotifyPayload]; behavior
   * rules: `docs/design/mqtt-notifications.md`. The handler is forgiving — malformed JSON
   * is a silent no-op; partial payloads use defaults.
   */
  private fun handleNotify(raw: String) {
    val spec = NotifyPayload.parse(raw) ?: return // empty/malformed/no-op
    if (spec.hasVisual) {
      // wake_screen defaults to true. Always call wake when requested — idempotent if the
      // device is already interactive, dismisses the photo dream if it's in front (PowerManager
      // reports isInteractive=true while dreaming, so a screen-on check alone misses it; and
      // PresenceHub.current.screen only reflects THIS process's dream service, which doesn't
      // help if a sibling package owns the active dream). 3s auto-release wake lock, no harm.
      if (spec.wakeScreen) ScreenControl.wake(appContext)
      val tap: (() -> Unit)? = spec.onTap?.let { target -> { routeTarget(target) } }
      NotificationOverlay.show(spec, tap)
    }
    if (!spec.sound.isNullOrBlank()) {
      val nm =
          appContext.getSystemService(Context.NOTIFICATION_SERVICE)
              as? android.app.NotificationManager
      val dndOff =
          nm == null ||
              nm.currentInterruptionFilter ==
                  android.app.NotificationManager.INTERRUPTION_FILTER_ALL
      if (dndOff) SoundPlayer.play(appContext, spec.sound, spec.volume)
      else Log.i(TAG, "DND active; suppressing notify sound")
    }
  }

  // --- state (device → broker) ------------------------------------------------

  private fun publishPresence(st: PresenceState) {
    val c = client ?: return
    // Use immortal's presence proxy when it has a reading; when it doesn't yet (UNKNOWN —
    // e.g. just after boot, before the first screensaver cycle) fall back to whether the
    // screen is on, a coarse "panel in use" signal, so the entity is never just
    // "unavailable". The `confident` attribute tells HA how far to trust it.
    val on =
        when (st.presence) {
          Presence.PRESENT -> true
          Presence.ABSENT -> false
          Presence.UNKNOWN -> isScreenOn()
        }
    c.publish("$base/presence/state", if (on) "ON" else "OFF", retain = true)
    c.publish(
        "$base/presence/attributes",
        JSONObject()
            .put("confident", st.confident)
            .put("source", mqttPresenceSource(st))
            .put("raw", st.presence.name.lowercase())
            .toString(),
        retain = true,
    )
    publishScreen()
  }

  /**
   * Publish the screen-state sensor from the LIVE display state. immortal's PresenceHub
   * screen field only changes on dream/sleep/interaction events, so it can read "off" while
   * the panel is actually on — reconcile against PowerManager, using the proxy only to tell
   * interactive from the screensaver. (The switch is optimistic, so it has no state topic.)
   */
  private fun publishScreen() {
    val c = client ?: return
    val enum =
        when {
          !isScreenOn() -> "off"
          PresenceHub.current.screen == ScreenState.DREAMING -> "dreaming"
          else -> "interactive"
        }
    c.publish("$base/screen/state", enum, retain = true)
  }

  private fun isScreenOn(): Boolean =
      runCatching {
            (appContext.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager).isInteractive
          }
          .getOrDefault(false)

  private fun publishMedia(st: NowPlayingState?) {
    val c = client ?: return
    val state =
        when (st?.state) {
          PlaybackState.PLAYING -> "playing"
          PlaybackState.PAUSED -> "paused"
          else -> "idle"
        }
    c.publish("$base/media_state/state", state, retain = true)
    c.publish("$base/media_title/state", st?.title.orEmpty(), retain = true)
    c.publish("$base/media_artist/state", st?.artist.orEmpty(), retain = true)
  }

  private fun publishBattery(i: Intent) {
    if (!hasBattery) return
    val c = client ?: return
    val level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
    val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
    if (level >= 0 && scale > 0) {
      c.publish("$base/battery/state", (level * 100 / scale).toString(), retain = true)
    }
    val charging = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
    c.publish("$base/charging/state", if (charging) "ON" else "OFF", retain = true)
  }

  private fun publishIp() {
    client?.publish("$base/ip/state", currentIp().ifBlank { "unknown" }, retain = true)
  }

  private fun readBatteryPresent(): Boolean {
    val i =
        appContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return false
    return i.getBooleanExtra(BatteryManager.EXTRA_PRESENT, false)
  }

  // --- discovery --------------------------------------------------------------

  private fun publishDiscovery(c: MqttClient) {
    // Two-way screen control (wake / off) now that ScreenControl.wake exists, plus a
    // read-only detail sensor.
    switchEntity(c, "screen_power", "Screen", icon = "mdi:monitor", optimistic = true)
    sensor(c, "screen", "Screen state", icon = "mdi:monitor")
    // Pre-1.41 shipped a one-way "Screen off" button; remove it so it doesn't orphan.
    publishConfig(c, "button", "screen_off", null)
    binarySensor(c, "presence", "Presence", deviceClass = "occupancy", jsonAttributes = true)

    if (hasBattery) {
      sensor(c, "battery", "Battery", deviceClass = "battery", unit = "%", stateClass = "measurement")
      binarySensor(c, "charging", "Charging", deviceClass = "battery_charging")
    }

    sensor(c, "media_state", "Media", icon = "mdi:music")
    sensor(c, "media_title", "Media title", icon = "mdi:music-note")
    sensor(c, "media_artist", "Media artist", icon = "mdi:account-music")
    button(c, "media_play_pause", "Play / pause", icon = "mdi:play-pause")
    button(c, "media_next", "Next track", icon = "mdi:skip-next")
    button(c, "media_previous", "Previous track", icon = "mdi:skip-previous")

    button(c, "go_home", "Home", icon = "mdi:home")
    button(c, "screensaver", "Screensaver", icon = "mdi:image-multiple")
    textEntity(c, "open", "Open", icon = "mdi:open-in-app")
    notifyEntity(c, "notify", "Notify")
    button(c, "identify", "Identify", icon = "mdi:bullhorn")
    sensor(c, "ip", "IP address", icon = "mdi:ip-network", diagnostic = true)
  }

  /** The (component, object) of every entity we publish — used to tear them down on disable. */
  private val allEntities: List<Pair<String, String>> =
      listOf(
          "switch" to "screen_power",
          "sensor" to "screen",
          "binary_sensor" to "presence",
          "sensor" to "battery",
          "binary_sensor" to "charging",
          "sensor" to "media_state",
          "sensor" to "media_title",
          "sensor" to "media_artist",
          "button" to "media_play_pause",
          "button" to "media_next",
          "button" to "media_previous",
          "button" to "go_home",
          "button" to "screensaver",
          "text" to "open",
          "notify" to "notify",
          "button" to "identify",
          "sensor" to "ip",
          "button" to "screen_off", // legacy (pre-1.41)
      )

  /** Remove this device's entities from HA by clearing their retained discovery configs. */
  private fun clearDiscovery(c: MqttClient) {
    allEntities.forEach { (component, obj) -> publishConfig(c, component, obj, null) }
    clearExtras(c, MqttExtraEntities.plan(false, emptySet(), MqttConfig.publishedExtras(appContext)).clear)
  }

  private fun device(): JSONObject =
      JSONObject()
          .put("identifiers", JSONArray().put("immortal_$id"))
          .put("name", FleetConfig.name(appContext))
          .put("model", Build.MODEL ?: "Portal")
          .put("manufacturer", "Meta")
          .put("sw_version", appVersion())

  private fun base(obj: String, name: String): JSONObject =
      JSONObject()
          .put("name", name)
          .put("unique_id", "immortal_${id}_$obj")
          .put("device", device())

  private fun sensor(
      c: MqttClient,
      obj: String,
      name: String,
      icon: String? = null,
      deviceClass: String? = null,
      unit: String? = null,
      stateClass: String? = null,
      diagnostic: Boolean = false,
  ) {
    val cfg =
        base(obj, name)
            .put("state_topic", "$base/$obj/state")
            .put("availability_topic", "$base/availability")
    icon?.let { cfg.put("icon", it) }
    deviceClass?.let { cfg.put("device_class", it) }
    unit?.let { cfg.put("unit_of_measurement", it) }
    stateClass?.let { cfg.put("state_class", it) }
    if (diagnostic) cfg.put("entity_category", "diagnostic")
    publishConfig(c, "sensor", obj, cfg)
  }

  private fun binarySensor(
      c: MqttClient,
      obj: String,
      name: String,
      deviceClass: String,
      jsonAttributes: Boolean = false,
  ) {
    val cfg =
        base(obj, name)
            .put("state_topic", "$base/$obj/state")
            .put("availability_topic", "$base/availability")
            .put("device_class", deviceClass)
            .put("payload_on", "ON")
            .put("payload_off", "OFF")
    if (jsonAttributes) cfg.put("json_attributes_topic", "$base/$obj/attributes")
    publishConfig(c, "binary_sensor", obj, cfg)
  }

  private fun button(c: MqttClient, obj: String, name: String, icon: String) {
    val cfg =
        base(obj, name)
            .put("command_topic", "$base/$obj/set")
            .put("payload_press", "PRESS")
            .put("availability_topic", "$base/availability")
            .put("icon", icon)
    publishConfig(c, "button", obj, cfg)
  }

  private fun switchEntity(
      c: MqttClient,
      obj: String,
      name: String,
      icon: String,
      optimistic: Boolean = false,
  ) {
    val cfg =
        base(obj, name)
            .put("command_topic", "$base/$obj/set")
            .put("availability_topic", "$base/availability")
            .put("payload_on", "ON")
            .put("payload_off", "OFF")
            .put("icon", icon)
    // Optimistic: no state_topic, so HA tracks the commanded state itself (avoids the
    // post-lockNow flap where the Portal still reports the screen on for ~10s).
    if (!optimistic) cfg.put("state_topic", "$base/$obj/state")
    publishConfig(c, "switch", obj, cfg)
  }

  private fun textEntity(c: MqttClient, obj: String, name: String, icon: String) {
    val cfg =
        base(obj, name)
            .put("command_topic", "$base/$obj/set")
            .put("state_topic", "$base/$obj/state")
            .put("availability_topic", "$base/availability")
            // It's really an automation target ("tell the panel to show X"), not a control
            // to mix in with the dashboard — config category keeps it off auto-dashboards.
            .put("entity_category", "config")
            .put("icon", icon)
    publishConfig(c, "text", obj, cfg)
  }

  /**
   * The MQTT `notify` discovery component (HA 2024.7+ `NotifyEntity`). HA exposes the
   * entity as a target for the `notify.send_message` action; only `message` reaches the
   * `command_template`, so Track 1 ships `{"message": "..."}` to the device. Rich payloads
   * use Track 2 (raw `mqtt.publish` to `<base>/notify/set`). See
   * `docs/design/mqtt-notifications.md` § *Home Assistant integration*.
   */
  private fun notifyEntity(c: MqttClient, obj: String, name: String) {
    val cfg =
        base(obj, name)
            .put("command_topic", "$base/$obj/set")
            .put("command_template", "{\"message\": {{ value|tojson }}}")
            .put("availability_topic", "$base/availability")
    publishConfig(c, "notify", obj, cfg)
  }

  /** Publish (or, when [cfg] is null, clear) a retained discovery config. */
  private fun publishConfig(c: MqttClient, component: String, obj: String, cfg: JSONObject?) {
    c.publish("homeassistant/$component/immortal_$id/$obj/config", cfg?.toString() ?: "", retain = true)
  }

  // --- misc -------------------------------------------------------------------

  private fun appVersion(): String =
      runCatching {
            appContext.packageManager.getPackageInfo(appContext.packageName, 0).versionName ?: "?"
          }
          .getOrDefault("?")

  private fun currentIp(): String =
      runCatching {
            NetworkInterface.getNetworkInterfaces()
                .toList()
                .filter { it.isUp && !it.isLoopback }
                .flatMap { it.inetAddresses.toList() }
                .firstOrNull { it is Inet4Address && it.isSiteLocalAddress }
                ?.hostAddress
                .orEmpty()
          }
          .getOrDefault("")

  private fun sleep(ms: Long) = runCatching { Thread.sleep(ms) }.let {}

  private companion object {
    const val TAG = "ImmortalMqtt"
    const val KEEPALIVE_SEC = 45
    const val PING_MS = 20_000L
    const val BACKOFF_MS = 4_000L
    const val TEARDOWN_WAIT_MS = 2_500L
    const val TEARDOWN_CONFIRM_MS = 1_500L
    const val PINGRESP = 0xD0
  }
}
