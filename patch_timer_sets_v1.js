// Timed exercises (type "duration": Pike Hold, Plank, Dead Hang ...) get a Start/Stop timer in the set row
// instead of weight + reps. Patches TrainScreens.kt in the current folder (pass a path to use another file).
const fs = require("fs");
const FILE = process.argv[2] || "app/src/main/java/com/sololeveling/app/TrainScreens.kt";
const buf = fs.readFileSync(FILE);
let text = buf.toString("utf8");
const refuse = m => { console.log("REFUSED: " + m + " Nothing changed."); process.exit(1); };
if (text.includes("\uFFFD")) refuse("file is not clean UTF-8.");
if (text.includes("/*TR_TIMER_V1*/")) { console.log("Already patched. Nothing changed."); process.exit(0); }
const crlf = text.includes("\r\n");
if (crlf && /(^|[^\r])\n/.test(text)) refuse("mixed line endings.");
text = text.replace(/\r\n/g, "\n");
const count = (s, sub) => s.split(sub).length - 1;
const bal = s => count(s, "{") - count(s, "}") + count(s, "(") - count(s, ")") + count(s, "[") - count(s, "]");

const edits = [
  // card: which exercises are timed
  ['    val hideW = ex.exType == "reps_only"\n',
   '    val timed = ex.exType == "duration"\n    val hideW = ex.exType == "reps_only" || timed\n'],
  // column header
  ['Text("REPS", color = TR_MUTED, fontSize = 10.sp, modifier = Modifier.weight(1f), textAlign = TextAlign.Center)',
   'Text(if (timed) "TIME" else "REPS", color = TR_MUTED, fontSize = 10.sp, modifier = Modifier.weight(1f), textAlign = TextAlign.Center)'],
  // pass to the row
  ['hideWeight = hideW,', 'hideWeight = hideW,\n                timed = timed,'],
  // tick button save (card)
  ['body["weight_lbs"] = s.weight.toDoubleOrNull()',
   'if (timed) body["duration_seconds"] = s.reps.toIntOrNull() else body["weight_lbs"] = s.weight.toDoubleOrNull()'],
  ['body["reps"] = s.reps.toIntOrNull()', 'if (!timed) body["reps"] = s.reps.toIntOrNull()'],
  // + Add Set: timed sets start blank
  ['ex.sets.add(TrSetUi(newId, "normal", last?.weight ?: "", last?.reps ?: "", false))',
   'ex.sets.add(TrSetUi(newId, "normal", last?.weight ?: "", if (timed) "" else (last?.reps ?: ""), false))'],
  // load saved seconds when reopening a workout
  ['(sm["reps"] as? Number)?.toInt()?.toString() ?: "",',
   '(sm["reps"] as? Number)?.toInt()?.toString() ?: (sm["duration_seconds"] as? Number)?.toInt()?.toString() ?: "",'],
  // row signature
  ['onDelete: () -> Unit, hideWeight: Boolean = false) {', 'onDelete: () -> Unit, hideWeight: Boolean = false, timed: Boolean = false) {'],
  // row autosave
  ['body["weight_lbs"] = set.weight.toDoubleOrNull()',
   'if (timed) body["duration_seconds"] = set.reps.toIntOrNull() else body["weight_lbs"] = set.weight.toDoubleOrNull()'],
  ['body["reps"] = set.reps.toIntOrNull()', 'if (!timed) body["reps"] = set.reps.toIntOrNull()'],
  // row cell
  ['        TrNumField(set.reps, { set.reps = it }, false, set.done, Modifier.weight(1f).padding(horizontal = 4.dp))\n',
   '        if (timed) TrTimerCell(set, Modifier.weight(1f).padding(horizontal = 4.dp)) else TrNumField(set.reps, { set.reps = it }, false, set.done, Modifier.weight(1f).padding(horizontal = 4.dp))\n'],
];
for (const [a] of edits) if (count(text, a) !== 1) refuse('"' + a.trim().slice(0, 70) + '" found ' + count(text, a) + " times (need 1).");

const TIMER =
"/*TR_TIMER_V1*/\n" +
"// Timed holds: tap Start, hold, tap Stop. The seconds go into the set (kept in set.reps, saved as duration_seconds).\n" +
"@Composable\n" +
"fun TrTimerCell(set: TrSetUi, modifier: Modifier) {\n" +
"    var startMs by remember { mutableStateOf(0L) }\n" +
"    var elapsed by remember { mutableStateOf(0) }\n" +
"    val running = startMs > 0L\n" +
"    LaunchedEffect(startMs) {\n" +
"        if (startMs > 0L) {\n" +
"            while (true) {\n" +
"                elapsed = ((System.currentTimeMillis() - startMs) / 1000L).toInt()\n" +
"                delay(200)\n" +
"            }\n" +
"        }\n" +
"    }\n" +
"    val saved = set.reps.toIntOrNull()\n" +
"    val bg = if (running) Color(0xFF7c2d12) else if (set.done) Color(0xFF14532d) else Color(0xFF1f2937)\n" +
"    val label = if (running) \"\\u25A0 \" + trFmtClock(elapsed.toLong()) else if (saved != null) trFmtClock(saved.toLong()) else \"\\u25B6 Start\"\n" +
"    Box(\n" +
"        modifier = modifier.background(bg, RoundedCornerShape(6.dp)).clickable {\n" +
"            if (running) {\n" +
"                val secs = ((System.currentTimeMillis() - startMs) / 1000L).toInt()\n" +
"                startMs = 0L\n" +
"                set.reps = secs.toString()\n" +
"            } else {\n" +
"                startMs = System.currentTimeMillis()\n" +
"                elapsed = 0\n" +
"            }\n" +
"        }.padding(vertical = 8.dp, horizontal = 4.dp),\n" +
"        contentAlignment = Alignment.Center\n" +
"    ) {\n" +
"        Text(label, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)\n" +
"    }\n" +
"}\n\n";
const N = "@Composable\nfun TrNumField(";
if (count(text, N) !== 1) refuse("TrNumField header found " + count(text, N) + " times (need 1).");

let out = text;
for (const [a, b] of edits) out = out.replace(a, () => b);
out = out.replace(N, () => TIMER + N);
if (bal(out) !== bal(text)) refuse("brackets do not balance after the change.");
if (crlf) out = out.replace(/\n/g, "\r\n");
fs.writeFileSync(FILE + ".bak_timer_sets_v1", buf);
fs.writeFileSync(FILE, out);
console.log("Patched");
