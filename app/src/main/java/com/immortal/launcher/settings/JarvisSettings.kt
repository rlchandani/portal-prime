/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.settings

import com.immortal.launcher.jarvis.wake.HearthpaneWake
import com.immortal.launcher.jarvis.wake.JarvisWakeConfig
import com.immortal.launcher.jarvis.wake.WakeWord
import com.immortal.launcher.jarvis.wake.capture.WakeCaptureActivity
import com.immortal.launcher.memory.JarvisKnowsActivity

/** Registry domain for Settings › Jarvis ([JarvisWakeConfig]); renders on-device and on the phone remote. */
internal object JarvisSettings {
  /** The nav row to "What Jarvis knows"; it stores nothing itself. */
  const val KNOWS_KEY = "whatJarvisKnows"

  /** The nav row to "Teach Jarvis your voice" (wake capture); owner-gated inside the screen. Stores nothing itself. */
  const val TEACH_VOICE_KEY = "teachJarvisVoice"

  val domain: SettingsDomain<JarvisWakeConfig.Settings> =
      SettingsDomain(
          id = "jarvis",
          title = "Jarvis",
          load = JarvisWakeConfig::load,
          specs =
              listOf(
                  BoolSpec(
                      "wakeOnScreens",
                      "Hey Jarvis on this Portal",
                      get = { it.wakeOnScreens },
                      set = JarvisWakeConfig::setWakeOnScreens,
                      // Corrected 2026-12-04: wake listens on the photo frame and through quiet hours
                      // (WakePolicy); the old text said it stopped there.
                      help = "Say “Hey Jarvis” while a Hearthpane screen is in front, including the photo frame. " +
                          "Listening happens on this Portal. It stops during calls and while the camera is in use. " +
                          "Each Portal has its own switch, and it can only be turned on at that Portal. To pause " +
                          "it for a while, press and hold the Jarvis mic.",
                      scope = SettingScope.DEVICE),
                  EnumSpec(
                      "wakeWord",
                      "Wake word",
                      get = { it.wakeWord },
                      set = JarvisWakeConfig::setWakeWord,
                      options = WakeWord.entries.map { it.setting to it.label },
                      coerce = { raw -> WakeWord.entries.firstOrNull { it.setting == raw }?.setting },
                      help = "The word that wakes Jarvis. “Hey Jarvis” is the most reliable and works out of the " +
                          "box; choose “Jarvis” once you have taught Jarvis your voice for it.",
                      visible = { _, s -> s.wakeOnScreens },
                      scope = SettingScope.HOUSEHOLD),
                  BoolSpec(
                      "wakeSound",
                      "Sound when it hears you",
                      get = { it.wakeSound },
                      set = JarvisWakeConfig::setWakeSound,
                      help = "A short soft tone the moment Jarvis hears “Hey Jarvis”, so you know it heard you " +
                          "before its card appears. Silent during quiet hours.",
                      visible = { _, s -> s.wakeOnScreens },
                      scope = SettingScope.HOUSEHOLD),
                  BoolSpec(
                      "arbitrateAcrossPortals",
                      "Only the nearest Portal answers",
                      get = { it.arbitrateAcrossPortals },
                      set = JarvisWakeConfig::setArbitrateAcrossPortals,
                      help = "When more than one Portal hears “Hey Jarvis” at once, only the one that " +
                          "heard it clearest — the closest — opens Jarvis and answers. The others stay " +
                          "quiet. Off: every Portal that hears it answers on its own.",
                      visible = { _, s -> s.wakeOnScreens },
                      scope = SettingScope.HOUSEHOLD),
                  BoolSpec(
                      "learnFromConversations",
                      "Jarvis learns from conversations",
                      get = { it.learnFromConversations },
                      set = JarvisWakeConfig::setLearnFromConversations,
                      help = "Jarvis picks up the teams, stocks and news you talk about, with nothing to set up, " +
                          "and uses them in later answers. What it learns is kept encrypted on your Portals and " +
                          "follows you between them. Closer reading, below, also sends your words to a cloud AI " +
                          "model; it is on unless you turn it off. Guests and children are never learned.",
                      scope = SettingScope.HOUSEHOLD),
                  BoolSpec(
                      "closerReading",
                      "Closer reading of conversations",
                      get = { it.closerReading },
                      set = JarvisWakeConfig::setCloserReading,
                      help = "After a chat ends, Jarvis sends your own words, as text, to a cloud AI model for a " +
                          "closer read of topics, places and threads to pick up. Off: only what this Portal " +
                          "recognises by itself is learned.",
                      visible = { _, s -> s.learnFromConversations },
                      scope = SettingScope.HOUSEHOLD),
                  NavSpec(
                      KNOWS_KEY,
                      "What Jarvis knows",
                      value = { _, s -> if (s.learnFromConversations) "" else "Off" },
                      activity = JarvisKnowsActivity::class.java,
                      help = "See, keep or forget what Jarvis learned.",
                      scope = SettingScope.HOUSEHOLD),
                  NavSpec(
                      TEACH_VOICE_KEY,
                      "Teach Jarvis your voice",
                      value = { _, _ -> "" },
                      activity = WakeCaptureActivity::class.java,
                      help = "Say “Hey Jarvis” five times so Jarvis knows your voice and wakes only for the " +
                          "people who live here. One voice per person; “Forget my voice” removes it. Only a voice " +
                          "signature is kept, on this Portal, never uploaded.",
                      scope = SettingScope.HOUSEHOLD),
              ),
          defaults = { JarvisWakeConfig.Settings() },
          onApplied = { context, _ -> HearthpaneWake.refresh(context) },
          // It opens this room's microphone: a phone may turn it off, only someone here may turn it on.
          portalOnlyToTurnOn = setOf("wakeOnScreens"),
      )
}
