/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.os.SystemClock
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Calendar
import java.util.Date
import java.util.TimeZone
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val CALENDAR_REFRESH_MS = 15 * 60_000L

/**
 * The personal / Family Home cards, shown in place of the shared widget area while someone is
 * recognised. Same 24 dp cards and 1.5 dp trim as Home; nothing jumps when it swaps in.
 */
@Composable
internal fun WhosTherePersonalHome(use24: Boolean, compactPortrait: Boolean, onNotYou: () -> Unit,
                                   modifier: Modifier = Modifier) {
  val ui by rememberWhosThereUi()
  val view = ui.view
  val viewKey = WhosThereViewPolicy.people(view) to (view is WhosThereView.Family)
  val cards: List<PersonalCard> = when (view) {
    is WhosThereView.Personal -> {
      val p = ui.person(view.personId) ?: return
      when (p.role) {
        WhosThereRole.KID -> listOf(PersonalCard.Routine(p), PersonalCard.Chores(p))
        WhosThereRole.TEEN -> listOf(PersonalCard.Day(p), PersonalCard.Reminders(p), PersonalCard.Chores(p))
        WhosThereRole.ADULT -> listOf(PersonalCard.Day(p), PersonalCard.Reminders(p))
      }
    }
    is WhosThereView.Family -> {
      val people = view.personIds.mapNotNull(ui::person)
      listOfNotNull(PersonalCard.FamilyDay(people), PersonalCard.ShowMine(people),
          people.firstOrNull { it.role.parentManaged }?.let { PersonalCard.Chores(it) })
    }
    WhosThereView.Shared -> return
  }
  // The mock's arrival: cards fade in one by one, ~90 ms apart. Composing one card per step also
  // spreads the work over several frames instead of one long frame when the Home changes.
  var shown by androidx.compose.runtime.remember(viewKey) { androidx.compose.runtime.mutableIntStateOf(0) }
  androidx.compose.runtime.LaunchedEffect(viewKey, cards.size) {
    for (i in 1..cards.size) {
      androidx.compose.runtime.withFrameNanos { }
      shown = i
      kotlinx.coroutines.delay(CARD_STAGGER_MS)
    }
  }
  // The panel covers the shared widgets kept alive underneath, so it takes every touch.
  val absorb = androidx.compose.runtime.remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
  Column(modifier.androidxClickable(absorb)) {
    NotYouRow(ui, onNotYou)
    if (compactPortrait) {
      Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        cards.forEachIndexed { i, c -> Slot(i < shown, Modifier.fillMaxWidth().weight(1f)) { m -> Card(c, ui, use24, m) } }
      }
    } else {
      Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
        cards.forEachIndexed { i, c -> Slot(i < shown, Modifier.fillMaxHeight().weight(1f)) { m -> Card(c, ui, use24, m) } }
      }
    }
  }
}

private const val CARD_STAGGER_MS = 90L

private fun Modifier.androidxClickable(source: androidx.compose.foundation.interaction.MutableInteractionSource): Modifier =
    clickable(interactionSource = source, indication = null) {}

/** A card's place in the grid: empty until its turn, then the card fades in (the grid never moves). */
@Composable
private fun Slot(visible: Boolean, modifier: Modifier, content: @Composable (Modifier) -> Unit) {
  if (!visible) { Spacer(modifier); return }
  val alpha = androidx.compose.runtime.remember { androidx.compose.animation.core.Animatable(0f) }
  androidx.compose.runtime.LaunchedEffect(Unit) { alpha.animateTo(1f, tween(320)) }
  content(modifier.graphicsLayer { cardArrival(alpha.value) })
}

private const val CARD_RISE_PX = 18f

/**
 * A card on its way in, [shown] 0..1. The fade goes to each thing the card draws: one alpha over the whole card made
 * the GPU draw it into an extra buffer on every frame, up to three cards at a time.
 */
internal fun GraphicsLayerScope.cardArrival(shown: Float) {
  alpha = shown
  compositingStrategy = CompositingStrategy.ModulateAlpha
  translationY = (1f - shown) * CARD_RISE_PX
}

private sealed interface PersonalCard {
  data class Day(val p: WhosTherePerson) : PersonalCard
  data class Reminders(val p: WhosTherePerson) : PersonalCard
  data class Chores(val p: WhosTherePerson) : PersonalCard
  data class Routine(val p: WhosTherePerson) : PersonalCard
  data class FamilyDay(val people: List<WhosTherePerson>) : PersonalCard
  data class ShowMine(val people: List<WhosTherePerson>) : PersonalCard
}

@Composable
private fun Card(card: PersonalCard, ui: WhosThereUi, use24: Boolean, modifier: Modifier) = when (card) {
  is PersonalCard.Day -> DayCard(ui, card.p, use24, modifier)
  is PersonalCard.Reminders -> PersonalRemindersCard(ui, card.p, modifier)
  is PersonalCard.Chores -> WhosThereKidChoresCard(card.p, modifier)
  is PersonalCard.Routine -> WhosThereKidRoutineCard(card.p, modifier)
  is PersonalCard.FamilyDay -> FamilyDayCard(ui, card.people, use24, modifier)
  is PersonalCard.ShowMine -> ShowMineCard(card.people, modifier)
}

/** Whose Home this is, or why private items are hidden on it. */
internal fun whosThereLabel(ui: WhosThereUi): String {
  val names = WhosThereViewPolicy.people(ui.view).mapNotNull { ui.person(it)?.name }
  val kidsMode = "Kids mode on this Portal hides private items".takeIf { ui.kids && ui.owner?.role?.parentManaged != true }
  return when {
    ui.view is WhosThereView.Family -> "Shared things only while you’re all here"
    (ui.view as? WhosThereView.Personal)?.confirm == true ->
      "Is this you, ${names.firstOrNull()}? ${kidsMode ?: "Private items stay hidden until you say so"}"
    kidsMode != null -> kidsMode
    (ui.view as? WhosThereView.Personal)?.picked == true ->
      "Private items stay hidden until the camera recognises ${names.firstOrNull().orEmpty()}"
    ui.hidePrivate && ReminderVisibility.whyHidden(ui) == ReminderVisibility.HideReason.CALL -> "You’re in a call, so private items are hidden"
    ui.hidePrivate && ui.canReveal -> "Someone else is here, so private items are hidden"
    else -> "Just for ${names.firstOrNull().orEmpty()}"
  }
}

/** "For Maya · Not you?" — the correction is always one tap away. */
@Composable
private fun NotYouRow(ui: WhosThereUi, onNotYou: () -> Unit) {
  // 72 dp so the pills keep the 64 dp touch floor (the 56 dp row squeezed them to 48).
  Row(Modifier.fillMaxWidth().heightIn(min = 72.dp).padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
    Text(whosThereLabel(ui), color = ApprovedHomePalette.Secondary, fontSize = 21.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
        modifier = Modifier.weight(1f))
    if ((ui.view as? WhosThereView.Personal)?.confirm == true) ApprovedHomePillButton("Yes, it’s me") { WhosThere.confirm() }
    Spacer(Modifier.width(12.dp))
    ApprovedHomePillButton(if (ui.view is WhosThereView.Family) "Who’s here?" else "Not you?") { onNotYou() }
  }
}

@Composable
internal fun PersonalCardFrame(modifier: Modifier, title: String, owner: @Composable () -> Unit, content: @Composable ColumnScope.() -> Unit) {
  ApprovedHomeSurface(modifier) {
    Column(Modifier.fillMaxSize().padding(horizontal = 28.dp, vertical = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
      Row(Modifier.fillMaxWidth().heightIn(min = 36.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, color = ApprovedHomePalette.Secondary, fontSize = 23.sp, fontWeight = FontWeight.Medium, maxLines = 1,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        owner()
      }
      content()
    }
  }
}

@Composable
internal fun OwnerChip(person: WhosTherePerson?, label: String = person?.name ?: "Family", lock: Boolean = false) {
  Row(Modifier.height(36.dp).clip(RoundedCornerShape(18.dp)).background(ApprovedHomePalette.Chrome).padding(horizontal = 6.dp),
      verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
    when {
      lock -> WhosThereGlyph(WtGlyph.LOCK, ApprovedHomePalette.Secondary, 20.dp, Modifier.padding(start = 4.dp))
      person != null -> WhosThereAvatar(person, 26.dp)
      else -> ApprovedHomeIcon("home", Modifier.size(20.dp).padding(start = 2.dp))
    }
    Text(label, color = ApprovedHomePalette.Secondary, fontSize = 18.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(end = 8.dp))
  }
}

/** Private text is covered by soft bars of the same size: the layout never jumps (Android 10 has no blur). */
internal fun Modifier.redacted(hidden: Boolean, color: Color): Modifier = if (!hidden) this else drawWithContent {
  drawRoundRect(color, cornerRadius = CornerRadius(size.height / 2, size.height / 2))
}

/** Today's events for a person's (or the family's) Home and personal briefing; [source] null = no calendar. */
internal data class DayData(val events: List<PersonalEvent>, val source: String?, val unavailable: Boolean,
    /** Midnight before the day that [at] picked; part of the data, so that Home is drawn again when the day turns. */
    val dayStart: Long = 0L) {
  /** Of the downloaded [events], what is still to come on the day of [nowMs]: as many as Home's cards show. */
  fun at(nowMs: Long, zone: TimeZone = TimeZone.getDefault(), limit: Int = WhosThereContent.HOME_EVENTS): DayData {
    val dayEnd = Calendar.getInstance(zone).apply {
      timeInMillis = nowMs
      add(Calendar.DAY_OF_YEAR, 1)
      set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis
    return copy(events = WhosThereContent.upcoming(events, nowMs, dayEnd, limit), dayStart = BegunEarlier.dayStart(nowMs, zone))
  }

  /** [at] with every event, for the personal briefing: it counts those it doesn't show. */
  fun allAt(nowMs: Long, zone: TimeZone = TimeZone.getDefault()): DayData = at(nowMs, zone, limit = Int.MAX_VALUE)
}

@Composable
private fun rememberPersonEvents(person: WhosTherePerson?, people: List<WhosTherePerson>): DayData {
  val context = LocalContext.current
  return rememberDayNow(rememberHomeClock(), person, people) {
    withContext(Dispatchers.IO) { loadWhosThereCalendar(context, person, people) }
  }
}

/**
 * What [clock] leaves of the day that [load] downloads: an event goes when it is over and the day turns at midnight,
 * without another download. A failed download is tried again as on the shared Home ([keepHomeCalendar]).
 */
@Composable
internal fun rememberDayNow(clock: State<Date>, person: WhosTherePerson?, people: List<WhosTherePerson>,
                            load: suspend () -> DayData): DayData {
  val zoneId = rememberZoneId(clock)
  val calendars = people.joinToString { it.id + it.name + it.calendarUrl }
  // Someone else's day starts from nothing: produceState would keep the last person's events until theirs are read.
  val read = androidx.compose.runtime.key(person?.id, calendars) {
    val pace = remember(zoneId) { HomeCalendarPace() }
    produceHomeState(DayData(emptyList(), null, false), zoneId) {
      keepHomeCalendar(pace, nowMs = { SystemClock.elapsedRealtime() }, failed = { it.unavailable }, reading = { it },
          refreshMs = CALENDAR_REFRESH_MS) { load() }
    }
  }.value
  return rememberByMinute(clock, read, zoneId) { now -> read.at(now) }.value
}

/**
 * Network: call off the main thread. The person's own feed, else the shared one filtered to them: everything still to
 * come in the coming weeks, so tomorrow is already there at midnight. [DayData.at] picks the day.
 */
private fun loadWhosThereCalendar(context: Context, person: WhosTherePerson?, people: List<WhosTherePerson>): DayData {
  val shared = ScreensaverConfig.load(context).calendarUrl?.takeIf { it.isNotBlank() }
  val own = person?.calendarUrl
  val url = own ?: shared ?: return DayData(emptyList(), null, false)
  val result = runCatching { CalendarFeed.read(url) }.getOrNull() ?: return DayData(emptyList(), url, true)
  val events = when {
    person == null -> WhosThereContent.forFamily(result.events, people)
    own != null -> WhosThereContent.fromOwnFeed(result.events, person)
    else -> WhosThereContent.fromShared(result.events, person, people)
  }
  return DayData(events, url, result.unavailable)
}

/** Network: call off the main thread. What is left of today, for the personal briefing. */
internal fun loadWhosThereDay(context: Context, person: WhosTherePerson?, people: List<WhosTherePerson>): DayData =
    loadWhosThereCalendar(context, person, people).allAt(System.currentTimeMillis())

@Composable
private fun DayCard(ui: WhosThereUi, p: WhosTherePerson, use24: Boolean, modifier: Modifier) {
  val day = rememberPersonEvents(p, ui.people)
  PersonalCardFrame(modifier, "${p.name}’s day", { OwnerChip(p) }) {
    EventList(day, use24, ui.hidePrivate, ownerOf = { if (it.owner == EventOwner.MINE) p else null },
        empty = if (day.source == null) "Add your calendar in Settings › People & Recognition › ${p.name}" else "Nothing else today")
    if (p.calendarUrl == null && day.source != null) {
      Text("From the family calendar: events tagged “${p.name}:” or #${p.name.lowercase()}", color = ApprovedHomePalette.Secondary,
          fontSize = 18.sp, maxLines = 2)
    }
  }
}

@Composable
private fun FamilyDayCard(ui: WhosThereUi, people: List<WhosTherePerson>, use24: Boolean, modifier: Modifier) {
  val day = rememberPersonEvents(null, people)
  PersonalCardFrame(modifier, if (people.size == 2) "Today for you both" else "Today for you all", { OwnerChip(null) }) {
    EventList(day, use24, hide = true, ownerOf = { e -> people.firstOrNull { e.owner == EventOwner.MINE && WhosThereContent.mentions(e.title, it.name) } },
        empty = if (day.source == null) "Add each person’s calendar in Settings › People & Recognition" else "Nothing else today")
  }
}

private const val TIME_WIDTH_DP = 96f
private const val TIME_AM_PM_WIDTH_DP = 112f
/** The coloured bar and the gap after it. */
private const val TIME_BAR_DP = 18f
private const val TITLE_MIN_WIDTH_DP = 120f

/**
 * The time column of a day card [availableDp] wide: "10:30 AM" on one line where the title keeps enough room, else
 * narrow, with AM or PM under the time.
 */
internal fun dayTimeWidthDp(use24: Boolean, fontScale: Float, availableDp: Float): Float {
  val scale = fontScale.coerceAtLeast(1f)
  val oneLine = TIME_AM_PM_WIDTH_DP * scale
  val fits = availableDp - oneLine - TIME_BAR_DP >= TITLE_MIN_WIDTH_DP * scale
  return if (!use24 && fits) oneLine else TIME_WIDTH_DP
}

/** "All day", "10:30 AM" or "10:30"; "Now" for what began before the day that starts at [dayStartMs]. */
internal fun dayEventTime(event: PersonalEvent, use24: Boolean, dayStartMs: Long): String = when {
  event.allDay -> "All day"
  BegunEarlier.applies(event.startMillis, event.allDay, dayStartMs) -> BegunEarlier.NOW
  else -> HouseholdClock.time(event.startMillis, use24)
}

@Composable
private fun EventList(day: DayData, use24: Boolean, hide: Boolean, ownerOf: (PersonalEvent) -> WhosTherePerson?, empty: String) {
  if (day.events.isEmpty()) {
    ApprovedHomeWidgetMessage(if (day.unavailable) "Calendar unavailable right now" else empty)
    return
  }
  BoxWithConstraints(Modifier.fillMaxWidth()) {
    val timeWidth = dayTimeWidthDp(use24, LocalDensity.current.fontScale, maxWidth.value).dp
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
      day.events.forEach { e ->
        val owner = ownerOf(e)
        val barColor = owner?.color?.tint?.argb() ?: Color(0xFF5C7CFA)
        val busy = e.private && hide
        Row(verticalAlignment = Alignment.CenterVertically) {
          Text(dayEventTime(e, use24, day.dayStart), color = ApprovedHomePalette.Text, fontSize = 22.sp,
              fontWeight = FontWeight.SemiBold, maxLines = 2, modifier = Modifier.width(timeWidth))
          Box(Modifier.width(4.dp).height(44.dp).clip(RoundedCornerShape(2.dp)).background(barColor))
          Column(Modifier.padding(start = 14.dp).weight(1f)) {
            Text(if (busy) WhosThereContent.PRIVATE_LABEL else e.title, color = ApprovedHomePalette.Text, fontSize = 23.sp,
                fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(if (busy) "Busy" + (owner?.let { " · ${it.name}" } ?: "") else (e.location ?: if (owner == null) "Family" else owner.name),
                color = ApprovedHomePalette.Secondary, fontSize = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
          }
        }
      }
    }
  }
}

@Composable
private fun ShowMineCard(people: List<WhosTherePerson>, modifier: Modifier) {
  PersonalCardFrame(modifier, "Just you? Show your Home", {}) {
    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
      people.take(3).forEach { p ->
        val shape = RoundedCornerShape(24.dp)
        Column(Modifier.weight(1f).fillMaxHeight().clip(shape).background(ApprovedHomePalette.Chrome)
            .tvFocusable(shape, focusScale = 1f, ringColor = ApprovedHomePalette.Accent) { WhosThere.showMine(p.id) },
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically)) {
          WhosThereAvatar(p, 84.dp)
          Text(p.name, color = ApprovedHomePalette.Text, fontSize = 25.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
          Text("Show mine", color = ApprovedHomePalette.Secondary, fontSize = 19.sp)
        }
      }
    }
  }
}
