package com.sololeveling.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.gson.Gson
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// ─── Gym monthly report tab (data from GET /api/train/report) ─── /*TR_REPORT*/

private val RP_GOLD = Color(0xFFFFD700)
private val RP_MUTED = Color(0xFF6b7689)
private val RP_GREEN = Color(0xFF10b981)
private val RP_RED = Color(0xFFf87171)
private val RP_TRACK = Color(0xFF2a2a3a)

private fun rpMap(text: String): Map<*, *> = (Gson().fromJson(text, Map::class.java) as? Map<*, *>) ?: emptyMap<Any, Any>()
private fun rpList(m: Map<*, *>, k: String): List<Map<*, *>> = (m[k] as? List<*>)?.mapNotNull { it as? Map<*, *> } ?: emptyList()
private fun rpInt(m: Map<*, *>, k: String): Int = (m[k] as? Number)?.toInt() ?: 0
private fun rpStr(m: Map<*, *>, k: String): String = (m[k] as? String) ?: ""
private fun rpNum(v: Int): String = String.format(Locale.US, "%,d", v)

private fun rpDur(seconds: Long): String {
    val m = Math.round(seconds / 60.0)
    return if (m >= 60) (m / 60).toString() + "h " + (m % 60).toString() + "m" else m.toString() + "m"
}

private fun rpShortDate(d: String): String {
    val p = d.split("-")
    if (p.size < 3) return d
    val names = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")
    val mi = (p[1].toIntOrNull() ?: 1) - 1
    return names[mi.coerceIn(0, 11)] + " " + (p[2].toIntOrNull() ?: 0)
}

private fun rpW(w: Double): String {
    val r = Math.round(w * 10.0) / 10.0
    return if (r % 1.0 == 0.0) r.toLong().toString() else r.toString()
}

@Composable
private fun RpCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier = Modifier.fillMaxWidth().background(Color(0xFF141414), RoundedCornerShape(10.dp)).padding(14.dp)) {
        Text(title, fontSize = 11.sp, color = RP_MUTED, letterSpacing = 1.5.sp)
        Spacer(Modifier.height(10.dp))
        content()
    }
}

@Composable
private fun RpLine(left: String, right: String, rightColor: Color = RP_MUTED) {
    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 5.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(left, color = Color.White, fontSize = 13.sp, modifier = Modifier.weight(1f))
        Spacer(Modifier.width(8.dp))
        Text(right, color = rightColor, fontSize = 12.sp, textAlign = TextAlign.End)
    }
}

@Composable
private fun RpBar(fraction: Float, height: Int, modifier: Modifier = Modifier) {
    Box(modifier = modifier.fillMaxWidth().height(height.dp).background(RP_TRACK, RoundedCornerShape(5.dp))) {
        Box(modifier = Modifier.fillMaxWidth(fraction.coerceIn(0f, 1f)).height(height.dp).background(RP_GOLD, RoundedCornerShape(5.dp)))
    }
}

@Composable
private fun RpStat(label: String, value: String, sub: String, subColor: Color, modifier: Modifier = Modifier) {
    Box(modifier = modifier.background(Color(0xFF1a1a1a), RoundedCornerShape(8.dp)).padding(10.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(label, fontSize = 10.sp, color = RP_MUTED)
            Spacer(Modifier.height(3.dp))
            Text(value, fontSize = 17.sp, fontWeight = FontWeight.Bold, color = Color.White)
            Spacer(Modifier.height(2.dp))
            Text(sub, fontSize = 11.sp, color = subColor)
        }
    }
}

@Composable
fun TrReportTab() {
    var month by remember { mutableStateOf("") }
    var data by remember { mutableStateOf<Map<*, *>?>(null) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(month) {
        loading = true
        try {
            val t = withContext(Dispatchers.IO) {
                trainCall("GET", "/api/train/report" + (if (month.isEmpty()) "" else "?month=" + month))
            }
            data = rpMap(t)
            error = null
        } catch (e: Exception) {
            error = e.message
        } finally {
            loading = false
        }
    }

    val d = data
    if (d == null) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            if (loading) CircularProgressIndicator(color = RP_GOLD)
            else Text("Could not load: " + (error ?: ""), color = RP_RED, fontSize = 13.sp)
        }
        return
    }

    val prevMonth = d["prev_month"] as? String
    val nextMonth = d["next_month"] as? String
    val workouts = rpInt(d, "workouts")
    val goal = rpInt(d, "goal")
    val pct = rpInt(d, "pct")
    val goalPerWeek = rpInt(d, "goal_per_week")
    val inProgress = (d["in_progress"] as? Boolean) == true
    val volChange = (d["volume_change_pct"] as? Number)?.toInt()
    val muscles = rpList(d, "muscles")
    val maxSets = muscles.maxOfOrNull { rpInt(it, "sets") }?.coerceAtLeast(1) ?: 1
    val prs = rpList(d, "prs")
    val improved = rpList(d, "improved")
    val behind = rpList(d, "behind")
    val top = rpList(d, "top_exercises")
    val weeks = rpList(d, "weeks")

    LazyColumn(modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Row(modifier = Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "‹", fontSize = 26.sp, color = if (prevMonth != null) RP_GOLD else RP_TRACK,
                    modifier = Modifier.clickable(enabled = prevMonth != null) { if (prevMonth != null) month = prevMonth }.padding(horizontal = 16.dp, vertical = 4.dp)
                )
                Text(rpStr(d, "label"), color = RP_GOLD, fontSize = 15.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp)
                Text(
                    "›", fontSize = 26.sp, color = if (nextMonth != null) RP_GOLD else RP_TRACK,
                    modifier = Modifier.clickable(enabled = nextMonth != null) { if (nextMonth != null) month = nextMonth }.padding(horizontal = 16.dp, vertical = 4.dp)
                )
            }
        }
        item {
            RpCard("WORKOUTS") {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Bottom) {
                    Text(
                        workouts.toString() + " of " + goal + " goal" + (if (inProgress) " (in progress)" else ""),
                        color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold
                    )
                    Text(pct.toString() + "%", color = RP_GOLD, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.height(10.dp))
                RpBar(pct / 100f, 8)
            }
        }
        item {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                RpStat(
                    "VOLUME", rpNum(rpInt(d, "volume_lbs")) + " lb",
                    if (volChange == null) "no data last month" else (if (volChange >= 0) "+" else "") + volChange + "% vs last month",
                    if (volChange == null) RP_MUTED else if (volChange >= 0) RP_GREEN else RP_RED,
                    Modifier.weight(1f)
                )
                RpStat(
                    "TIME", rpDur((d["duration_seconds"] as? Number)?.toLong() ?: 0L),
                    rpNum(rpInt(d, "sets")) + " working sets", RP_MUTED, Modifier.weight(1f)
                )
            }
        }
        item {
            RpCard("MUSCLE GROUPS WORKED (SETS)") {
                muscles.forEach { m ->
                    val sets = rpInt(m, "sets")
                    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(rpStr(m, "name"), color = Color(0xFFb8c0cc), fontSize = 13.sp, modifier = Modifier.width(92.dp))
                        RpBar(sets.toFloat() / maxSets.toFloat(), 10, Modifier.weight(1f))
                        Text(sets.toString(), color = Color.White, fontSize = 13.sp, textAlign = TextAlign.End, modifier = Modifier.width(34.dp))
                    }
                    if ((m["least"] as? Boolean) == true) {
                        Text("↑ least trained this month", color = RP_RED, fontSize = 11.sp, modifier = Modifier.padding(start = 92.dp))
                    }
                }
            }
        }
        item {
            RpCard("PERSONAL RECORDS (" + prs.size + ")") {
                if (prs.isEmpty()) Text("No new PRs this month.", color = RP_MUTED, fontSize = 13.sp)
                prs.forEach { p ->
                    val bw = (p["bodyweight"] as? Boolean) == true
                    val reps = rpInt(p, "reps")
                    val w = (p["weight_lbs"] as? Number)?.toDouble() ?: 0.0
                    RpLine(rpStr(p, "title"), (if (bw) reps.toString() + " reps" else rpW(w) + " lb × " + reps) + " · " + rpShortDate(rpStr(p, "date")))
                }
                Spacer(Modifier.height(6.dp))
                Text("Beats your best from all earlier months. First-ever logged lifts are not counted.", color = RP_MUTED, fontSize = 10.sp)
            }
        }
        item {
            RpCard("MOST IMPROVED") {
                if (improved.isEmpty()) Text("Nothing up vs last month.", color = RP_MUTED, fontSize = 13.sp)
                improved.forEach { x ->
                    RpLine(rpStr(x, "title"), "+" + rpInt(x, "pct") + "% · 1RM " + rpInt(x, "prev_1rm") + " → " + rpInt(x, "cur_1rm"), RP_GREEN)
                }
            }
        }
        item {
            RpCard("BEHIND LAST MONTH") {
                if (behind.isEmpty()) Text("Nothing down vs last month.", color = RP_MUTED, fontSize = 13.sp)
                behind.forEach { x ->
                    RpLine(rpStr(x, "title"), rpInt(x, "pct").toString() + "% · 1RM " + rpInt(x, "prev_1rm") + " → " + rpInt(x, "cur_1rm"), RP_RED)
                }
            }
        }
        item {
            RpCard("TOP EXERCISES BY VOLUME") {
                if (top.isEmpty()) Text("No weighted sets this month.", color = RP_MUTED, fontSize = 13.sp)
                top.forEach { x -> RpLine(rpStr(x, "title"), rpNum(rpInt(x, "volume_lbs")) + " lb") }
            }
        }
        item {
            RpCard("WORKOUTS PER WEEK (GOAL " + goalPerWeek + ")") {
                weeks.forEach { w ->
                    val c = rpInt(w, "count")
                    RpLine("Week of " + rpShortDate(rpStr(w, "week")), c.toString() + " / " + goalPerWeek, if (c >= goalPerWeek) RP_GREEN else RP_MUTED)
                }
                Spacer(Modifier.height(6.dp))
                Text("First and last weeks may be partial; only this month's workouts count.", color = RP_MUTED, fontSize = 10.sp)
            }
        }
        item { Spacer(Modifier.height(16.dp)) }
    }
}
