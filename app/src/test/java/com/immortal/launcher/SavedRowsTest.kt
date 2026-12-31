/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import android.content.Context
import android.util.Log
import com.immortal.launcher.jarvis.HomeRoutines
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.Mockito
import org.mockito.stubbing.Answer

/** The real stores over in-memory preferences: a damaged list loses only what can't be read, and never silently. */
class SavedRowsTest {
  @get:Rule val folder = TemporaryFolder()

  private fun ids(raw: String?) = SavedRows.read(raw) { it.getString("id") }

  @Test fun `a sound list is read whole and is not damaged`() {
    assertEquals(SavedRows.Read(listOf("a", "b"), false), ids("""[{"id":"a"},{"id":"b"}]"""))
    for (nothing in listOf(null, "", "[]")) assertEquals(SavedRows.Read(emptyList<String>(), false), ids(nothing))
  }

  @Test fun `an entry that can't be used costs only itself`() {
    assertEquals(SavedRows.Read(listOf("a", "b"), true), ids("""[{"id":"a"},7,null,{"no":"id"},{"id":"b"}]"""))
  }

  @Test fun `what stands before a break still counts`() {
    for (rest in listOf("", ",", ",{", ",{\"id\":\"b", ",{\"id\":}]"))
      assertEquals(rest, SavedRows.Read(listOf("a"), true), ids("""[{"id":"a"}$rest"""))
    for (junk in listOf("not-json", "{", "[")) assertEquals(junk, SavedRows.Read(emptyList<String>(), true), ids(junk))
  }

  @Test fun `a damaged timer list keeps its readable timers and the old text`() {
    val raw = """[{"id":"one","label":"Secret soup","dur":1000,"end":5},{"id":"bad","label":"Secret tea"},""" +
        """{"id":"two","label":"Secret pie","dur":1000,"end":6}]"""
    val store = Store("immortal_timers", "timers", raw)
    store.logged { log ->
      assertEquals(listOf("one", "two"), TimerConfig.load(store.context).map { it.id })
      assertEquals("Reading writes nothing", 0, store.prefs.writeCount)

      TimerConfig.forget(store.context, "one")
      assertEquals(listOf("two"), TimerConfig.load(store.context).map { it.id })
      assertEquals(raw, store.aside())
      TimerConfig.forget(store.context, "two")
      assertEquals("[]", store.saved())
      assertEquals("A sound list later doesn't replace it", raw, store.aside())
      assertEquals(1, log.size)
      assertFalse(log.single(), log.single().contains("Secret"))
    }
  }

  @Test fun `a start with an unreadable timer list keeps the text and logs it once`() {
    val store = Store("immortal_timers", "timers", "not-json")
    store.logged { log ->
      repeat(3) { TimerConfig.rearmAll(store.context) }
      assertEquals("not-json", store.aside())
      assertEquals("not-json", store.saved())
      assertEquals(1, log.size)
      assertEquals(1, store.prefs.writeCount)
    }
  }

  @Test fun `a sound timer list leaves nothing aside`() {
    val store = Store("immortal_timers", "timers", """[{"id":"one","label":"Soup","dur":1000,"end":5}]""")
    store.logged { log ->
      TimerConfig.forget(store.context, "one")
      assertNull(store.aside())
      assertTrue(log.isEmpty())
    }
  }

  @Test fun `a damaged camera list keeps the other cameras, and the log has no address`() {
    val raw = """[{"id":1,"name":"Door","url":"rtsp://user:secret@door.example/live"},"broken",""" +
        """{"id":2,"name":"Yard","url":"rtsp://yard.example/live"}]"""
    val store = Store("immortal_cameras", "cameras", raw)
    store.logged { log ->
      assertEquals(listOf(1L, 2L), CameraConfig.load(store.context).map { it.id })
      assertEquals("Reading writes nothing", 0, store.prefs.writeCount)
      CameraConfig.add(store.context, "Gate", "rtsp://gate.example/live")
      assertEquals(listOf("Door", "Yard", "Gate"), CameraConfig.load(store.context).map { it.name })
      assertEquals(raw, store.aside())
      assertEquals(1, log.size)
      for (told in listOf("rtsp", "secret", "Door")) assertFalse(log.single(), log.single().contains(told))
    }
  }

  @Test fun `an unreadable camera list is kept before the next camera is saved over it`() {
    val store = Store("immortal_cameras", "cameras", "not-json")
    store.logged {
      CameraConfig.add(store.context, "Gate", "rtsp://gate.example/live")
      assertEquals(listOf("Gate"), CameraConfig.load(store.context).map { it.name })
      assertEquals("not-json", store.aside())
    }
  }

  @Test fun `a damaged feed list keeps the other feeds and the old text`() {
    val raw = """[{"id":1,"name":"One","url":"https://one.example/rss"},{"id":2,"name":"Two"},""" +
        """{"id":3,"name":"Three","url":"https://three.example/rss"},{"id":"""
    val store = Store("immortal_news", "feeds", raw)
    store.logged { log ->
      assertEquals(listOf(1L, 3L), NewsConfig.load(store.context).map { it.id })
      assertEquals("Reading writes nothing", 0, store.prefs.writeCount)
      assertTrue(NewsConfig.add(store.context, "Four", "https://four.example/rss"))
      assertEquals(listOf("One", "Three", "Four"), NewsConfig.load(store.context).map { it.name })
      assertEquals(raw, store.aside())
      NewsConfig.remove(store.context, 1L)
      assertEquals(listOf("Three", "Four"), NewsConfig.load(store.context).map { it.name })
      assertNull("A private feed's address goes with it", store.aside())
      assertEquals(1, log.size)
      assertFalse(log.single(), log.single().contains("example"))
    }
  }

  @Test fun `damaged Home Assistant tiles keep the other tiles and the old text`() {
    val raw = """[{"id":"light.example","name":"Lamp"},null,{"id":"lock.example","name":"Lock"}]"""
    val store = Store("immortal_ha", "entities", raw)
    store.logged { log ->
      assertEquals(listOf("light.example", "lock.example"), HaConfig.entities(store.context).map { it.entityId })
      assertEquals("Reading writes nothing", 0, store.prefs.writeCount)
      HaConfig.addEntity(store.context, "fan.example", "Fan")
      assertEquals(listOf("Lamp", "Lock", "Fan"), HaConfig.entities(store.context).map { it.name })
      assertEquals(raw, store.aside())
      HaConfig.removeEntity(store.context, "lock.example")
      assertNull(store.aside())
      assertEquals(1, log.size)
      assertFalse(log.single(), log.single().contains("example"))
    }
  }

  @Test fun `a damaged home note costs only itself and the text is kept`() {
    val notes = HomeNotes(active = listOf(HomeNote("a", "Example", 1, text = "Secret \"active\": [soup]"), HomeNote("b", "Example", 2, text = "Tea")),
        gone = listOf(GoneNote(HomeNote("c", "Example", 3, text = "Pie"), HomeNotes.DISMISSED, 4)), links = mapOf("l" to "opened"))
    assertEquals(SavedRows.Read(listOf(notes), false), HomeNotes.read(notes.toJson()))
    assertEquals(SavedRows.Read(emptyList<HomeNotes>(), false), HomeNotes.read(null))
    val raw = JSONObject(notes.toJson()).apply { getJSONArray("active").put(1, JSONObject().put("id", "b")) }.toString()
    val store = Store("immortal_share_notes", "notes", raw)
    store.logged { log ->
      repeat(2) { assertEquals(notes.copy(active = notes.active.take(1)), HomeNoteStore.saved(store.prefs)) }
      assertEquals(raw, store.aside())
      assertEquals(1, log.size)
      for (told in listOf("Secret", "Example")) assertFalse(log.single(), log.single().contains(told))
    }
  }

  @Test fun `home notes before a break are kept`() {
    val a = """{"id":"a","from":"Example","at":1,"text":"Say \"active\": now"}"""
    val gone = """{"note":{"id":"c","from":"Example","at":3,"text":"Pie"},"why":"dismissed","at":4}"""
    val inActive = HomeNotes.read("""{"active":[$a,{"id":"b","fr""")
    assertTrue(inActive.damaged)
    assertEquals(listOf("a"), inActive.rows.single().active.map { it.id })
    val inGone = HomeNotes.read("""{"active":[$a],"gone":[$gone,{"no""")
    assertTrue(inGone.damaged)
    assertEquals(listOf("a"), inGone.rows.single().active.map { it.id })
    assertEquals(listOf("c"), inGone.rows.single().gone.map { it.note.id })
  }

  @Test fun `a damaged household timer costs only itself and the text is kept`() {
    val timer = SharedTimerOps.create("a1b2c3d4e5f6", "Secret soup", "Kitchen", SharedTimer.PHONE_ORIGIN, 600_000L, 1_000_000L, "kitchen")!!
    val raw = SharedTimerWire.encodeStore(listOf(timer)).dropLast(1) + ",{\"i\":\"b1b2c3d4e5f6\",\"n\":\"Secret tea\"}]"
    val store = Store("immortal_shared_timers", "timers", raw)
    store.logged { log ->
      repeat(2) { assertEquals(listOf(timer), SharedTimers.saved(store.prefs)) }
      assertEquals(raw, store.aside())
      assertEquals(1, log.size)
      assertFalse(log.single(), log.single().contains("Secret"))
    }
  }

  @Test fun `rooms and calls before a break are kept`() {
    val rooms = listOf(CallPeer("22222222-2222-2222-2222-222222222222", "Kitchen", 5, favourite = true))
    val cut = CallPeerCodec.encode(rooms).dropLast(1) + ",{\"id\":\"3333"
    assertEquals(SavedRows.Read(rooms, true), CallPeerCodec.read(cut))
    assertEquals(rooms, CallPeerCodec.decode(cut))
    assertEquals(SavedRows.Read(rooms, false), CallPeerCodec.read(CallPeerCodec.encode(rooms)))
    assertTrue(CallHistory.read("[{\"i\":\"bad\"}]").damaged)
    assertFalse(CallHistory.read(null).damaged)
    val store = Store("hearthpane_calling_data", "peers", cut)
    store.logged { log ->
      repeat(2) { SavedRows.keepDamagedText(store.prefs, "peers", "Test", CallPeerCodec::read) }
      assertEquals(cut, store.aside())
      assertFalse(log.single(), log.single().contains("Kitchen"))
    }
  }

  @Test fun `a damaged coin list keeps the other coins`() {
    val raw = """[{"id":"bitcoin","symbol":"BTC"},{"symbol":"?"},{"id":"solana","symbol":"SOL"}]"""
    val store = Store("immortal_crypto", "coins", raw)
    store.logged { log ->
      assertEquals(listOf("bitcoin", "solana"), CryptoConfig.load(store.context).map { it.id })
      CryptoConfig.add(store.context, "example", "EX")
      assertEquals(raw, store.aside())
      CryptoConfig.remove(store.context, "bitcoin")
      CryptoConfig.remove(store.context, "example")
      assertEquals(listOf("solana"), CryptoConfig.load(store.context).map { it.id })
      assertNull(store.aside())
      assertFalse(log.single(), log.single().contains("solana"))
      CryptoConfig.remove(store.context, "solana")
      assertTrue("Emptied by hand", CryptoConfig.load(store.context).isEmpty())
    }
    assertEquals(CryptoConfig.DEFAULTS, CryptoConfig.load(Store("immortal_crypto", "coins", "not-json").context))
  }

  @Test fun `a coin or a Home Assistant entry saved twice is listed once and removed whole`() {
    val coins = Store("immortal_crypto", "coins",
        """[{"id":"bitcoin","symbol":"BTC"},{"id":"solana","symbol":"SOL"},{"id":"Bitcoin ","symbol":"XBT"}]""")
    val entries = Store("immortal_ha", "entities",
        """[{"id":"light.a","name":"Lamp"},{"id":"light.b","name":"Shelf"},{"id":"light.a ","name":"Old lamp"}]""")
    coins.logged { log ->
      assertEquals(listOf("BTC", "SOL"), CryptoConfig.load(coins.context).map { it.symbol })
      assertEquals(listOf("Lamp", "Shelf"), HaConfig.entities(entries.context).map { it.name })
      assertEquals("Reading writes nothing", listOf(0, 0), listOf(coins.prefs.writeCount, entries.prefs.writeCount))
      CryptoConfig.remove(coins.context, "bitcoin")
      HaConfig.removeEntity(entries.context, "light.a")
      assertEquals(listOf("SOL"), CryptoConfig.load(coins.context).map { it.symbol })
      assertEquals(listOf("Shelf"), HaConfig.entities(entries.context).map { it.name })
      assertTrue("A double is no damage", log.isEmpty())
    }
  }

  @Test fun `damaged ticker lists keep the other tickers`() {
    val raw = """["AAPL",7,"T&X","BRK.B","MS"""
    val stocks = Store("immortal_stocks", "tickers", raw)
    val options = Store("immortal_options", "tickers", raw)
    stocks.logged { log ->
      assertEquals(listOf("AAPL", "BRK.B"), StocksConfig.load(stocks.context))
      assertTrue(StocksConfig.add(stocks.context, "EX"))
      assertTrue(OptionsScanConfig.addTicker(options.context, "EX"))
      assertEquals(listOf(raw, raw), listOf(stocks.aside(), options.aside()))
      StocksConfig.remove(stocks.context, "AAPL")
      assertEquals(listOf("BRK.B", "EX"), StocksConfig.load(stocks.context))
      OptionsScanConfig.removeTicker(options.context, "AAPL")
      assertEquals(listOf("BRK.B", "EX"), OptionsScanConfig.tickers(options.context))
      assertEquals(listOf(null, null), listOf(stocks.aside(), options.aside()))
      assertEquals(2, log.size)
      assertTrue(log.none { "BRK" in it })
    }
    val old = Store("immortal_stocks", "tickers", """["T&X","AAPL"]""")
    old.logged { log ->
      StocksConfig.remove(old.context, "AAPL")
      assertNull("Refused by today's rule, not damaged", old.aside())
      assertTrue(log.isEmpty())
    }
  }

  @Test fun `removing a camera clears the kept text with its password`() {
    val raw = """[{"id":1,"name":"Door","url":"rtsp://user:secret@door.example/live"},"broken",""" +
        """{"id":2,"name":"Yard","url":"rtsp://yard.example/live"}]"""
    val kept = Store("immortal_cameras", "cameras", raw)
    kept.logged {
      CameraConfig.add(kept.context, "Gate", "rtsp://gate.example/live")
      CameraConfig.remove(kept.context, 99L)
      assertEquals("Nothing was removed", raw, kept.aside())
      CameraConfig.remove(kept.context, 1L)
    }
    val direct = Store("immortal_cameras", "cameras", raw)
    direct.logged { log ->
      CameraConfig.remove(direct.context, 1L)
      assertEquals("Still told of the damage", 1, log.size)
      assertFalse(log.single(), log.single().contains("secret"))
    }
    for (store in listOf(kept, direct)) {
      assertTrue(CameraConfig.load(store.context).any { it.name == "Yard" })
      assertFalse(store.prefs.all.toString(), store.prefs.all.toString().contains("secret"))
    }
  }

  @Test fun `a kept text goes after thirty days`() {
    val day = 24 * 60 * 60_000L
    val prefs = SavedRows.PLACES.groupBy({ it.first }, { it.second })
        .mapValues { (_, keys) -> ScreensaverTestPrefs(keys.associateWith { "not-json" }) }
    val context = Mockito.mock(Context::class.java)
    prefs.forEach { (file, saved) -> Mockito.`when`(context.getSharedPreferences(file, Context.MODE_PRIVATE)).thenReturn(saved) }
    fun kept() = SavedRows.PLACES.count { (file, key) -> prefs.getValue(file).contains(key + "_damaged") }
    Store("immortal_news", "feeds", "").logged {
      SavedRows.PLACES.forEach { (file, key) -> SavedRows.keepDamaged(prefs.getValue(file), key, "Test", { it }) }
    }
    val now = System.currentTimeMillis()
    SavedRows.dropOld(context, now + 29 * day)
    assertEquals(SavedRows.PLACES.size, kept())
    SavedRows.dropOld(context, now + 31 * day)
    assertEquals(0, kept())
    prefs.forEach { (_, saved) -> assertTrue("Only the kept text goes", saved.all.values.all { it == "not-json" }) }
  }

  @Test fun `a damaged widget list keeps the other widgets when one is added`() {
    fun widget(id: String) = HomeWidgetStore.HomeWidget(kind = HomeWidgetStore.KIND_WEATHER, customId = id)
    val raw = HomeWidgetStore.serialize(listOf(widget("one"), widget("two"))).dropLast(1) + ",{\"kind\":\"clo"
    val store = Store("immortal_home_widgets", "widgets", raw)
    store.logged { log ->
      assertEquals(listOf("one", "two"), HomeWidgetStore.load(store.context).map { it.customId })
      HomeWidgetStore.add(store.context, widget("three"))
      assertEquals(listOf("one", "two", "three"), HomeWidgetStore.load(store.context).map { it.customId })
      assertEquals(raw, store.aside())
      assertEquals(1, log.size)
    }
  }

  @Test fun `damaged folders and orders keep what can be read`() {
    val folders = Store("immortal_layout", "assignments", """{"com.a":"Secret folder","com.b":7,"com.c":"Play","com.d":"Pl""")
    folders.logged { log ->
      val read = mapOf("com.a" to "Secret folder", "com.c" to "Play")
      assertEquals(read, UserLayout.load(folders.context))
      val raw = folders.saved()
      UserLayout.save(folders.context, read + ("com.e" to "Play"))
      assertEquals(3, UserLayout.load(folders.context).size)
      assertEquals(raw, folders.aside())
      assertFalse(log.single(), log.single().contains("Secret"))
    }
    val raw = """["app:a",7,"","app:b","app"""
    for ((key, save) in listOf<Pair<String, (Context) -> Unit>>(
        "home_order" to { c: Context -> UserLayout.saveOrder(c, UserLayout.loadOrder(c)) },
        "grid_order" to { c: Context -> UserLayout.saveGridOrder(c, UserLayout.loadGridOrder(c)) },
        "grid_slots" to { c: Context -> UserLayout.saveGridSlots(c, UserLayout.loadGridSlots(c)) })) {
      val store = Store("immortal_layout", key, raw)
      store.logged { save(store.context) }
      assertEquals(key, raw, store.aside())
      assertEquals(key, if (key == "grid_slots") """["app:a","","","app:b"]""" else """["app:a","app:b"]""", store.saved())
    }
  }

  @Test fun `a damaged voice routine costs only itself`() {
    fun entry(name: String) = """{"name":"$name","steps":["close the blinds"]}"""
    val raw = "[" + entry("Secret film") + """,{"name":"Broken"},""" + entry("Reading") + "]"
    val store = Store("immortal_home_routines", "routines", raw)
    store.logged { log ->
      val read = HomeRoutines.load(store.context)
      assertEquals(listOf("Secret film", "Reading"), read.map { it.name })
      HomeRoutines.save(store.context, read + read[0].copy(name = "Lunch"))
      assertEquals(raw, store.aside())
      assertFalse(log.single(), log.single().contains("Secret"))
      HomeRoutines.save(store.context, read.drop(1))
      assertNull(store.aside())
      assertEquals(listOf("Reading"), HomeRoutines.load(store.context).map { it.name })
    }
  }

  @Test fun `one damaged item no longer empties the household list`() {
    val now = 1_800_000_000_000L
    var list = HouseholdListOps.add(HouseholdListState(), "Secret eggs", "Kitchen", now).state
    list = HouseholdListOps.add(list, "Bananas", "Kitchen", now).state
    val json = HouseholdListCodec.encodeState(list)
    json.getJSONArray("items").put(JSONObject().put("id", "half")).put("junk")
    val file = File(folder.root, "household_list.json").apply { writeText(json.toString()) }
    file.setLastModified(now)
    logging { log ->
      repeat(2) { assertEquals(list, HouseholdListStore.decode(file, file.readBytes(), nowMs = now)) }
      assertEquals(json.toString(), SavedFiles.aside(file).readText())
      assertEquals(1, log.size)
      assertFalse(log.single(), log.single().contains("Secret"))
      assertNull("Another Portal's list is still taken whole or not at all", HouseholdListCodec.decodeState(json, now))
      file.writeText(HouseholdListCodec.encodeState(list).toString())
      file.setLastModified(now)
      assertEquals("A clock behind at boot", list, HouseholdListStore.decode(file, file.readBytes(), nowMs = 0L))
      assertEquals(1, log.size)
    }
  }

  @Test fun `an unreadable file is moved away, its text is not logged, and it goes after thirty days`() {
    val file = File(folder.root, "household_chores.json").apply { writeText("Secret"); setLastModified(1_000L) }
    logging { log ->
      SavedFiles.setAside(file, "Test", IllegalStateException("at character 6 of Secret"))
      assertFalse(file.exists())
      assertFalse(log.single(), log.single().contains("Secret"))
      val kept = SavedFiles.aside(file)
      SavedFiles.dropOld(folder.root)
      assertEquals("Kept from today on, however old it was", "Secret", kept.readText())
      SavedFiles.dropOld(folder.root, System.currentTimeMillis() + 31L * 24 * 60 * 60_000)
      assertFalse(kept.exists())
    }
  }

  @Test fun `damaged chores and reminders are left out, and the file with them is kept`() {
    fun <T> check(name: String, json: JSONObject, list: String, sound: T, decode: (File, ByteArray) -> T) {
      val file = File(folder.root, name).apply { writeText(json.toString()) }
      logging { log ->
        assertEquals(sound, decode(file, file.readBytes()))
        assertFalse("Nothing is damaged", SavedFiles.aside(file).exists())
        json.getJSONArray(list).put(JSONObject().put("i", "half").put("t", "Secret"))
        file.writeText(json.toString())
        repeat(2) { assertEquals(sound, decode(file, file.readBytes())) }
        assertEquals(json.toString(), SavedFiles.aside(file).readText())
        assertEquals(1, log.size)
        assertFalse(log.single(), log.single().contains("Secret"))
      }
    }
    check("household_chores.json", ChoreCodec.encodeState(ChoreFixtures.state), "chores", ChoreFixtures.state, ChoreStore::decode)
    check("household_reminders.json", ReminderCodec.encodeState(ReminderFixtures.state), "r", ReminderFixtures.state, ReminderStore::decode)
  }

  @Test fun `a child's ticks of today survive a damaged routine run next to them`() {
    val clock = object : RoutineClock {
      override fun nowLocalMs() = RoutineFixtures.at(RoutineFixtures.MON, 7, 20)
      override fun toUtcMs(localMs: Long) = localMs
    }
    val run = RoutineSchedule.startRun(RoutineFixtures.morning(), RoutineFixtures.at(RoutineFixtures.MON, 7, 15), false)
        .copy(ticks = mapOf("Secret" to listOf("all")))
    val raw = "[" + RoutineRunLogic.runJson(run) + ",{\"rid\":\"r2\",\"da"
    val store = Store("immortal_routines", "runs", raw)
    Mockito.`when`(store.context.applicationContext).thenReturn(store.context)
    val repo = RoutineRepository(PrefsRoutineStorage(store.context), clock)
    store.logged { log ->
      assertEquals(mapOf(run.rid to run), repo.runs())
      assertTrue(repo.putRun(run.copy(rid = "r3")))
      assertEquals(setOf(run.rid, "r3"), repo.runs().keys)
      assertEquals(raw, store.aside())
      assertFalse(log.single(), log.single().contains("Secret"))
    }
  }

  @Test fun `a clock that is behind at boot never shortens the thirty days`() {
    val day = 24 * 60 * 60_000L
    val now = System.currentTimeMillis()
    val dated = Store("immortal_news", "feeds", "not-json")
    val file = File(folder.root, "household_list.json").apply { writeText("Secret") }
    logging {
      SavedRows.keepDamaged(dated.prefs, "feeds", "Test", { it })
      SavedFiles.setAside(file, "Test", IllegalStateException())
    }
    val undated = Store("immortal_cameras", "cameras", "[]")
    undated.prefs.edit().putString("cameras_damaged", "not-json").apply()
    val context = Mockito.mock(Context::class.java)
    val others = ScreensaverTestPrefs()
    Mockito.`when`(context.getSharedPreferences(Mockito.anyString(), Mockito.anyInt())).thenAnswer { call ->
      when (call.getArgument<String>(0)) {
        "immortal_news" -> dated.prefs
        "immortal_cameras" -> undated.prefs
        else -> others
      }
    }
    val at = dated.prefs.getLong("feeds_damaged_at", 0L)
    for (behind in listOf(0L, SavedRows.CLOCK_SET_MS - 1)) {
      SavedRows.dropOld(context, behind)
      SavedFiles.dropOld(folder.root, behind)
    }
    SavedRows.dropOld(context, at - 1)
    assertEquals("Its date stays", at, dated.prefs.getLong("feeds_damaged_at", 0L))
    assertEquals("Its days count from when the clock is set", at - 1, undated.prefs.getLong("cameras_damaged_at", 0L))
    SavedFiles.aside(file).setLastModified(5_000L)
    SavedFiles.dropOld(folder.root, now)
    SavedRows.dropOld(context, now + 29 * day)
    SavedFiles.dropOld(folder.root, now + 29 * day)
    assertEquals(listOf("not-json", "not-json"), listOf(dated.aside(), undated.aside()))
    assertTrue(SavedFiles.aside(file).exists())
    SavedRows.dropOld(context, now + 31 * day)
    SavedFiles.dropOld(folder.root, now + 31 * day)
    assertEquals(listOf(null, null), listOf(dated.aside(), undated.aside()))
    assertFalse(SavedFiles.aside(file).exists())
  }

  @Test fun `a new release does not start the thirty days again`() {
    val before = SavedRows.CLOCK_SET_MS - 24 * 60 * 60_000L
    val store = Store("immortal_news", "feeds", "[]")
    store.prefs.edit().putString("feeds_damaged", "not-json").putLong("feeds_damaged_at", before).apply()
    val context = Mockito.mock(Context::class.java)
    val others = ScreensaverTestPrefs()
    Mockito.`when`(context.getSharedPreferences(Mockito.anyString(), Mockito.anyInt())).thenAnswer { call ->
      if (call.getArgument<String>(0) == "immortal_news") store.prefs else others
    }
    val kept = SavedFiles.aside(File(folder.root, "household_list.json")).apply { writeText("Secret"); setLastModified(before) }
    for (now in listOf(SavedRows.CLOCK_SET_MS, before + SavedRows.KEPT_MS - 1_000)) {
      SavedRows.dropOld(context, now)
      SavedFiles.dropOld(folder.root, now)
      assertTrue(store.aside() == "not-json" && kept.exists())
    }
    SavedRows.dropOld(context, before + SavedRows.KEPT_MS)
    SavedFiles.dropOld(folder.root, before + SavedRows.KEPT_MS)
    assertNull(store.aside())
    assertFalse(kept.exists())
  }

  private class Store(file: String, private val key: String, raw: String) {
    val prefs = ScreensaverTestPrefs(mapOf(key to raw))
    val context: Context = Mockito.mock(Context::class.java)

    init {
      assertTrue("Its kept text would never go", file to key in SavedRows.PLACES)
      Mockito.`when`(context.getSharedPreferences(file, Context.MODE_PRIVATE)).thenReturn(prefs)
    }

    fun saved(): String? = prefs.getString(key, null)
    fun aside(): String? = prefs.getString(key + "_damaged", null)

    fun logged(block: (List<String>) -> Unit) = logging(block)
  }

  private companion object {
    fun logging(block: (List<String>) -> Unit) {
      val lines = mutableListOf<String>()
      Mockito.mockStatic(Log::class.java, Answer<Any?> { call ->
        lines += call.arguments.joinToString(" ")
        0
      }).use { block(lines) }
    }
  }
}
