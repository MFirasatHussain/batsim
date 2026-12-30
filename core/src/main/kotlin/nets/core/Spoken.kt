package nets.core

import kotlin.math.hypot

/** Turns a spoken sentence into a change to the field. Plain word matching, no language model. */
object Spoken {
    /** [field] is null when nothing changed; [words] says what happened or why not. */
    class Answer(val field: Field?, val words: String)

    /** Other things people, or the speech recogniser, call each position. */
    private val also = mapOf(
        "slip" to "First slip", "gulley" to "Gully", "short third man" to "Short third", "third" to "Third man", "deep third" to "Third man", "deep third man" to "Third man",
        "backward square leg" to "Backward square", "deep backward square leg" to "Deep backward square", "short fine" to "Short fine leg", "deep fine leg" to "Fine leg",
        "sweeper" to "Deep cover", "sweeper cover" to "Deep cover", "deep square" to "Deep square leg", "covers" to "Cover", "deep covers" to "Deep cover", "deep mid off" to "Long-off", "deep mid on" to "Long-on",
        "deep long off" to "Long-off", "deep long on" to "Long-on", "wicket keeper" to "Keeper", "wicketkeeper" to "Keeper", "keeper" to "Keeper", "bowler" to "Bowler")

    fun clean(s: String) = (" " + s.lowercase().replace(Regex("[^a-z0-9 ]"), " ") + " ")
        .replace(Regex(" (1st|2nd|3rd) ")) { mapOf("1st" to " first ", "2nd" to " second ", "3rd" to " third ")[it.groupValues[1]]!! }
        .replace(" mid wicket ", " midwicket ").replace(Regex(" mid(off|on) "), " mid $1 ").replace(Regex(" long(off|on) "), " long $1 ").replace(Regex(" (mid|long) of "), " $1 off ")
        .replace(" legs ", " leg ").replace(Regex(" (square|fine|long|short) lag "), " $1 leg ").replace(Regex(" +"), " ").trim()

    private val phrases: List<Pair<List<String>, String>> = (Positions.names.map { clean(it) to it } + also.toList()).map { it.first.split(' ') to it.second }.sortedByDescending { it.first.size }

    /** The positions in a sentence in order, each with where it starts. The longest name wins, so "short third man" isn't "third man". */
    private fun find(w: List<String>): List<Pair<Int, String>> {
        val out = ArrayList<Pair<Int, String>>(); var i = 0
        while (i < w.size) {
            val p = phrases.firstOrNull { i + it.first.size <= w.size && w.subList(i, i + it.first.size) == it.first }
            if (p == null) { i++; continue }
            // "third man 2" and the like, when a place is crowded
            val end = i + p.first.size; val n = w.getOrNull(end)?.toIntOrNull()
            out += i to if (n != null) "${p.second} $n" else p.second
            i = end
        }
        return out
    }

    private val deeper = setOf("deep", "deeper", "back", "out", "boundary", "rope"); private val closer = setOf("in", "closer", "up", "circle", "shorter")
    private val no = setOf("dont", "not", "no", "never")

    fun apply(field: Field, rules: Rules, said: String): Answer? {
        val w = clean(said).split(' ')
        if (w.any { it in no } || "don" in w) return null
        if ("standard" in w && ("field" in w || "normal" in w)) return Answer(Field.standard, "Standard field")
        val found = find(w).map { it.second }
        fun who(n: String) = field.fielders.indexOfFirst { it.name == n }
        fun low(s: String) = s.lowercase()
        val locked = found.firstOrNull { it == "Keeper" || it == "Bowler" }
        if (locked != null) return Answer(null, "The ${low(locked)} stays put")
        fun move(i: Int, to: Fielder): Answer {
            val from = field.fielders[i].name
            val next = field.copy(fielders = field.fielders.mapIndexed { k, f -> if (k == i) to else f }).named()
            if (rules.excess(next) > rules.excess(field)) return Answer(null, "Can't do that. " + rules.broken(next).first().words)
            return Answer(next, "$from moved to ${low(next.fielders[i].name)}")
        }
        fun spot(n: String) = Positions.all.firstOrNull { it.name == n }
        when (found.size) {
            0 -> return null
            1 -> {
                val n = found[0]; val i = who(n)
                // the words around the position, so the "deep" in "deep midwicket" isn't taken as a direction
                val at = find(w)[0].first; val size = phrases.first { at + it.first.size <= w.size && w.subList(at, at + it.first.size) == it.first }.first.size
                val rest = (w.take(at) + w.drop(at + size)).toSet()
                if (i >= 0) {
                    val f = field.fielders[i]
                    // "bring cover in", "push point back"
                    val out = rest.any { it in deeper }; val near = rest.any { it in closer }
                    if (out == near) return Answer(null, "There's already someone at ${low(n)}")
                    val inside = Positions.inCircle(f.x, f.y)
                    if (out && !inside) return Answer(null, "${f.name} is already outside the circle")
                    if (near && inside) return Answer(null, "${f.name} is already in the circle")
                    val spots = Positions.all.filter { Positions.inCircle(it.x, it.y) == near && (out || it.distance > 18) }
                    return move(i, spots.minByOrNull { val a = it.copy(distance = 30.0); val b = f.copy(distance = 30.0); hypot(a.x - b.x, a.y - b.y) }!!)
                }
                // "a fielder at gully": the nearest one goes, among those who can without breaking a rule
                val to = spot(n) ?: return Answer(null, "Nobody is at ${low(n)}")
                val tries = field.fielders.indices.filter { !field.fielders[it].fixed }.sortedBy { hypot(field.fielders[it].x - to.x, field.fielders[it].y - to.y) }.map { move(it, to) }
                return tries.firstOrNull { it.field != null } ?: tries.first()
            }
            2 -> {
                val i = who(found[0]); val to = spot(found[1])
                if (i < 0) return Answer(null, "Nobody is at ${low(found[0])}")
                if (to == null || who(found[1]) >= 0) return Answer(null, "There's already someone at ${low(found[1])}")
                return move(i, to)
            }
            else -> return Answer(null, "One move at a time, please")
        }
    }

    /** The recogniser gives several guesses, best first. The first one that changes the field wins, then the first that made sense at all. */
    fun best(field: Field, rules: Rules, guesses: List<String>): Answer? {
        val a = guesses.mapNotNull { apply(field, rules, it) }
        return a.firstOrNull()?.takeIf { it.field != null } ?: a.firstOrNull { it.field != null && a.first().words.startsWith("Nobody") } ?: a.firstOrNull()
    }
}
