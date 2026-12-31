/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.util.Log
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/** What "Type a message" offers again: [messages] newest first. */
internal data class TypedAgain(val on: Boolean, val messages: List<String>) {
  /** Guests don't see what the household wrote. */
  fun shown(guests: Boolean): List<String> = if (guests) emptyList() else messages

  companion object {
    val OFF = TypedAgain(on = false, messages = emptyList())
  }
}

/** The saved list, pure. */
internal object TypedAnnouncementRows {
  const val MAX = 5
  private const val TEXT = "t"

  /** Each text once, however it is capitalized; the latest spelling stays. */
  fun with(messages: List<String>, text: String): List<String> =
      (listOf(text) + messages.filterNot { it.equals(text, ignoreCase = true) }).take(MAX)

  fun encode(messages: List<String>): String = JSONArray(messages.map { JSONObject().put(TEXT, it) }).toString()

  fun read(raw: String?): SavedRows.Read<String> = SavedRows.read(raw) { DinnerMessage.custom(it.optString(TEXT))?.text }
}

/**
 * The typed announcements this Portal sent, in one small file. Every call returns at once; the flag and the file are
 * only touched on [worker], one call after the other. While the flag is off nothing is kept, and what was there goes.
 * [warn] never gets a text.
 */
internal class TypedAnnouncementStore(
    private val file: () -> File?,
    private val enabled: () -> Boolean,
    private val worker: Executor,
    private val warn: (String) -> Unit,
) {
  private val mutable = MutableStateFlow(TypedAgain.OFF)
  /** Off until the first [refresh] is done. */
  val state: StateFlow<TypedAgain> = mutable.asStateFlow()

  /** The sheet opened, or the flag was changed. */
  fun refresh() = change { it }

  /** [message] was sent from this Portal's sheet. Only a typed one counts, and not while [guests] are here. */
  fun sent(message: DinnerMessage, guests: Boolean) {
    if (message.kind != DinnerKind.CUSTOM || guests) return
    change { TypedAnnouncementRows.with(it, message.text) }
  }

  fun forget(text: String) = change { messages -> messages - text }

  private fun change(next: (List<String>) -> List<String>) = worker.execute {
    if (!enabled()) {
      mutable.value = TypedAgain.OFF
      write(emptyList())
      return@execute
    }
    val held = mutable.value
    // Not readable just now: saving would replace what is there, so nothing changes and the next call reads again.
    val before = (if (held.on) held.messages else read()) ?: return@execute
    val after = next(before)
    mutable.value = TypedAgain(on = true, messages = after)
    if (after != before) write(after)
  }

  /** Null when the file is there but can't be read; no file is an empty list. */
  private fun read(): List<String>? = contained<List<String>>("read") {
    val saved = file()?.takeIf { it.exists() } ?: return@contained emptyList<String>()
    val found = TypedAnnouncementRows.read(saved.readText())
    if (found.damaged) warn("typed announcements are damaged: ${found.rows.size} could be read")
    found.rows.distinct().take(TypedAnnouncementRows.MAX)
  }

  /** A whole new file takes the old one's place, or the old one stays. An empty list leaves no file. */
  private fun write(messages: List<String>) {
    contained<Unit>("saved") {
      val target = file() ?: return@contained
      val temporary = File(target.path + ".tmp")
      if (messages.isEmpty()) {
        for (old in listOf(temporary, target)) if (old.exists() && !old.delete()) throw IOException("delete failed")
        return@contained
      }
      target.parentFile?.mkdirs()
      FileOutputStream(temporary).use { output ->
        output.write(TypedAnnouncementRows.encode(messages).toByteArray(Charsets.UTF_8))
        output.fd.sync()
      }
      if (!temporary.renameTo(target)) throw IOException("rename failed")
    }
  }

  private fun <T> contained(what: String, work: () -> T): T? = try {
    work()
  } catch (failure: IOException) {
    null.also { warn("typed announcements not $what (${failure.javaClass.simpleName})") }
  } catch (failure: SecurityException) {
    null.also { warn("typed announcements not $what (${failure.javaClass.simpleName})") }
  }
}

/**
 * "Type a message" offers what was typed before. Off from the start, and for this Portal only. The texts are in
 * `no_backup`: neither Android's backup nor the fleet's has them.
 */
internal object TypedAnnouncements {
  private const val TAG = "ImmortalDinner"
  private const val PREFS = "immortal_typed_announcements"
  private const val KEY_ENABLED = "enabled"
  private const val FILE = "typed_announcements.json"
  private val worker = Executors.newSingleThreadExecutor { task ->
    Thread(task, "hearthpane-typed-io").apply { isDaemon = true }
  }
  @Volatile private var store: TypedAnnouncementStore? = null

  fun isOn(context: Context): Boolean = prefs(context).getBoolean(KEY_ENABLED, false)

  /** Switching it off also removes what was kept. */
  fun setOn(context: Context, on: Boolean) {
    prefs(context).edit().putBoolean(KEY_ENABLED, on).apply()
    of(context).refresh()
  }

  fun of(context: Context): TypedAnnouncementStore = store ?: synchronized(this) {
    store ?: context.applicationContext.let { app ->
      // noBackupFilesDir is null only on a JVM test mock; File(null, name) would write to the working directory.
      TypedAnnouncementStore({ app.noBackupFilesDir?.let { File(it, FILE) } }, { isOn(app) }, worker, { Log.w(TAG, it) })
    }.also { store = it }
  }

  private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}

/**
 * On the Portal Mini turned the keyboard leaves about 325 dp ([KeyboardCard.maxDp]), and the usual sheet has its field
 * at the end of that. With the chips the sheet starts higher there and who it reaches stands beside the title, so that
 * the field and the chips are both above the keyboard.
 */
internal object TypedAgainLayout {
  const val SHEET_TOP = 16
  const val SHEET_PADDING = 24
  const val GAP = 8
  const val FIELD = 120
  const val CHIP = 64

  fun tight(on: Boolean, layout: LayoutClass): Boolean = on && layout.compactLandscape

  /** Where the chips end in the tight sheet, with a title row [largestRowDp] high. */
  fun chipsBottom(largestRowDp: Int): Int = SHEET_TOP + SHEET_PADDING + largestRowDp + GAP + FIELD + GAP + CHIP
}

/** One line that scrolls sideways. A tap only fills the field; holding one removes it. */
@Composable
internal fun TypedAgainChips(messages: List<String>, onFill: (String) -> Unit, onForget: (String) -> Unit, modifier: Modifier = Modifier) {
  Row(modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(14.dp),
      verticalAlignment = Alignment.CenterVertically) {
    messages.forEach { message ->
      key(message) {
        val shape = RoundedCornerShape((TypedAgainLayout.CHIP / 2).dp)
        Box(Modifier.heightIn(min = TypedAgainLayout.CHIP.dp).widthIn(max = 460.dp).clip(shape).background(ApprovedHomePalette.Chrome)
            .border(1.dp, ApprovedHomePalette.Border, shape)
            .tvFocusable(shape, focusScale = 1f, ringColor = ApprovedHomePalette.Accent, onLongClick = { onForget(message) },
                onLongClickLabel = "Remove", onClickLabel = "Put in the field") { onFill(message) }
            .padding(horizontal = 26.dp, vertical = 10.dp), contentAlignment = Alignment.Center) {
          Text(message, color = ApprovedHomePalette.Text, fontSize = 24.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
      }
    }
  }
}
