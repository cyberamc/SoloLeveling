package com.sololeveling.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.gson.Gson
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// ─── Reward fund + Entertainment unlock (Routine screen) ─── /*REWARD_FUND*/

private val RF_GOLD = Color(0xFFFFD700)
private val RF_MUTED = Color(0xFF6b7689)
private val RF_LABEL = Color(0xFF6b7bd6)
private val RF_GREEN = Color(0xFF4ade80)
private val RF_TEXT = Color(0xFFe0e0f0)
private val RF_RED = Color(0xFFFF6B6B)

private fun rfMap(text: String): Map<*, *> = (Gson().fromJson(text, Map::class.java) as? Map<*, *>) ?: emptyMap<Any, Any>()
private fun rfInt(m: Map<*, *>?, k: String): Int = (m?.get(k) as? Number)?.toInt() ?: 0
private fun rfMoney(v: Double): String {
    val r = Math.round(v).toDouble()
    return "\$" + (if (v == r) r.toLong().toString() else String.format(Locale.US, "%.2f", v))
}

@Composable
fun EntertainmentRow(studyDone: Boolean, meditateDone: Boolean) {
    val unlocked = studyDone && meditateDone
    val missing = listOfNotNull(if (!studyDone) "Study" else null, if (!meditateDone) "Meditation" else null).joinToString(" + ")
    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.Top) {
        Text(
            text = "UNLOCK",
            fontSize = 12.sp, fontWeight = FontWeight.Bold,
            color = RF_LABEL,
            modifier = Modifier.width(76.dp)
        )
        Text(
            text = if (unlocked) "\uD83D\uDD13 Entertainment unlocked" else "\uD83D\uDD12 Entertainment locked \u2014 needs $missing",
            fontSize = 14.sp,
            color = if (unlocked) RF_GREEN else RF_TEXT
        )
    }
}

@Composable
fun RewardFundCard(refreshKey: Int, readOnly: Boolean = false) {
    var data by remember { mutableStateOf<Map<*, *>?>(null) }
    var reload by remember { mutableStateOf(0) }
    var showSpend by remember { mutableStateOf(false) }
    var amountText by remember { mutableStateOf("") }
    var noteText by remember { mutableStateOf("") }
    var errorText by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(refreshKey, reload) {
        try {
            val t = withContext(Dispatchers.IO) { trainCall("GET", "/api/reward-fund") }
            data = rfMap(t)
        } catch (e: Exception) {
            android.util.Log.e("REWARDFUND", "load: " + e.message)
        }
    }

    val d = data
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "FUND",
                fontSize = 12.sp, fontWeight = FontWeight.Bold,
                color = RF_LABEL,
                modifier = Modifier.width(76.dp)
            )
            Text(
                text = if (d == null) "Loading\u2026" else rfMoney((d["balance"] as? Number)?.toDouble() ?: 0.0) + " available",
                fontSize = 14.sp, fontWeight = FontWeight.Bold,
                color = RF_GOLD,
                modifier = Modifier.weight(1f)
            )
            if (!readOnly && d != null) {
                Text(
                    text = "Spend",
                    fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                    color = RF_GOLD,
                    modifier = Modifier
                        .background(Color(0xFF2a2a2a), shape = RoundedCornerShape(8.dp))
                        .clickable { amountText = ""; noteText = ""; errorText = null; showSpend = true }
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                )
            }
        }
        if (d != null) {
            val week = d["week"] as? Map<*, *>
            if (week == null) {
                Text(
                    text = "Starts Monday, " + (d["start_label"] as? String ?: ""),
                    fontSize = 12.sp, color = RF_MUTED,
                    modifier = Modifier.padding(start = 76.dp, top = 4.dp)
                )
            } else {
                val pay = rfInt(week, "pay")
                val steps = rfInt(week, "steps")
                val study = rfInt(week, "study")
                val stepsGoal = rfInt(week, "steps_goal")
                val studyGoal = rfInt(week, "study_goal")
                Text(
                    text = "This week: Steps $steps / $stepsGoal days" + (if (steps >= stepsGoal) " \u2713" else "") + "  \u00b7  +\$$pay",
                    fontSize = 12.sp, color = if (steps >= stepsGoal) RF_GREEN else RF_MUTED,
                    modifier = Modifier.padding(start = 76.dp, top = 4.dp)
                )
                Text(
                    text = "Study $study / $studyGoal days" + (if (study >= studyGoal) " \u2713" else "") + "  \u00b7  +\$$pay",
                    fontSize = 12.sp, color = if (study >= studyGoal) RF_GREEN else RF_MUTED,
                    modifier = Modifier.padding(start = 76.dp, top = 2.dp)
                )
            }
            val history = (d["history"] as? List<*>)?.mapNotNull { it as? Map<*, *> } ?: emptyList()
            history.take(3).forEach { h ->
                val earn = (h["kind"] as? String) == "earn"
                Text(
                    text = (if (earn) "+" else "\u2212") + rfMoney((h["amount"] as? Number)?.toDouble() ?: 0.0) + " \u00b7 " + (h["label"] as? String ?: ""),
                    fontSize = 11.sp, color = if (earn) RF_GREEN else RF_MUTED,
                    modifier = Modifier.padding(start = 76.dp, top = 2.dp)
                )
            }
        }
    }

    if (showSpend) {
        AlertDialog(
            onDismissRequest = { showSpend = false },
            containerColor = Color(0xFF1a1a1a),
            titleContentColor = Color.White,
            textContentColor = Color.White,
            title = { Text("Spend from fund") },
            text = {
                Column {
                    BasicTextField(
                        value = amountText,
                        onValueChange = { amountText = it },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        textStyle = TextStyle(color = Color.White, fontSize = 16.sp),
                        cursorBrush = SolidColor(RF_GOLD),
                        modifier = Modifier.fillMaxWidth().background(Color(0xFF2a2a3a), RoundedCornerShape(8.dp)).padding(12.dp),
                        decorationBox = { inner ->
                            Box {
                                if (amountText.isEmpty()) Text("Amount (\$)", color = RF_MUTED, fontSize = 16.sp)
                                inner()
                            }
                        }
                    )
                    Spacer(Modifier.height(10.dp))
                    BasicTextField(
                        value = noteText,
                        onValueChange = { noteText = it },
                        singleLine = true,
                        textStyle = TextStyle(color = Color.White, fontSize = 16.sp),
                        cursorBrush = SolidColor(RF_GOLD),
                        modifier = Modifier.fillMaxWidth().background(Color(0xFF2a2a3a), RoundedCornerShape(8.dp)).padding(12.dp),
                        decorationBox = { inner ->
                            Box {
                                if (noteText.isEmpty()) Text("What did you spend it on?", color = RF_MUTED, fontSize = 16.sp)
                                inner()
                            }
                        }
                    )
                    if (errorText != null) {
                        Spacer(Modifier.height(8.dp))
                        Text(errorText ?: "", color = RF_RED, fontSize = 13.sp)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val amt = amountText.trim().toDoubleOrNull()
                    if (amt == null || amt <= 0.0) {
                        errorText = "Enter an amount above 0"
                    } else {
                        scope.launch {
                            val err = withContext(Dispatchers.IO) {
                                try {
                                    trainCall("POST", "/api/reward-fund/spend", mapOf("amount" to amt, "note" to noteText.trim()))
                                    null
                                } catch (e: Exception) {
                                    val m = e.message ?: "Could not save"
                                    if (m.contains("Not enough")) "Not enough in the fund" else m
                                }
                            }
                            if (err == null) { showSpend = false; reload++ } else errorText = err
                        }
                    }
                }) { Text("Spend", color = RF_GOLD) }
            },
            dismissButton = {
                TextButton(onClick = { showSpend = false }) { Text("Cancel", color = RF_MUTED) }
            }
        )
    }
}
