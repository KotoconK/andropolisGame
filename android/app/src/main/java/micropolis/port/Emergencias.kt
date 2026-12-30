package micropolis.port

/**
 * Fire trucks and police cars that drive along roads. Plain Kotlin (no Android), run on the
 * sim thread. They are not saved with the city and do not act during background play.
 * Positions are tiles; the map is column-major, tiles[x * H + y].
 */
internal const val MAP_COLS = 120
internal const val MAP_ROWS = 100
internal const val VEHICLE_FIRE = 0
internal const val VEHICLE_POLICE = 1

private const val FIRE_FIRST = 56
private const val FIRE_LAST = 63
private const val FIRE_STATION_CENTRE = 765
private const val POLICE_STATION_CENTRE = 774
private const val FIRE_REACH = 4        // how far from the road a truck can spray
private const val POLICE_REACH = 7      // how close to the monster a car has to be
private const val MONSTER_STRENGTH = 60

internal fun isRoadTile(t: Int) = t in 64..206 || t == 237 || t == 238
internal fun isFireTile(t: Int) = t in FIRE_FIRST..FIRE_LAST

internal class Vehicle(val kind: Int, val station: Int, var path: IntArray) {
    var at = 0                          // index in path
    var progress = 0                    // sim ticks towards the next tile
    var work = 0
    val tile get() = path[at]
    val arrived get() = at == path.size - 1
}

/** What one step changed: tiles whose fire was put out, and whether the monster gave up. */
internal class StepResult(val extinguished: List<Int>, val repelMonster: Boolean, val dispatched: Boolean)

internal class Emergencies {
    val vehicles = ArrayList<Vehicle>()
    private var sinceDispatch = 0
    private var sinceAttack = 0
    var monsterDamage = 0
        private set

    fun clear() { vehicles.clear(); monsterDamage = 0; sinceDispatch = 0; sinceAttack = 0 }

    /**
     * Advance by `ticks` sim ticks. Levels are 1..3. `monster` is the tile the monster is on,
     * or -1. Police only fight it from level 2.
     */
    fun step(tiles: ShortArray, ticks: Int, fireLevel: Int, policeLevel: Int, monster: Int): StepResult {
        val out = ArrayList<Int>()
        var repel = false
        var dispatched = false
        if (monster < 0) {
            monsterDamage = 0
            vehicles.removeAll { it.kind == VEHICLE_POLICE }
        }
        repeat(ticks) {
            if (sinceDispatch-- <= 0) {
                sinceDispatch = 8
                if (dispatchFire(tiles, fireLevel)) dispatched = true
                if (monster >= 0 && policeLevel >= 2 && dispatchPolice(tiles, policeLevel, monster)) dispatched = true
            }
            val done = ArrayList<Vehicle>()
            for (v in vehicles) {
                val level = if (v.kind == VEHICLE_FIRE) fireLevel else policeLevel
                if (!v.arrived) {
                    if (++v.progress >= ticksPerTile(level)) { v.progress = 0; v.at++ }
                } else if (v.kind == VEHICLE_FIRE) {
                    if (++v.work >= workTicks(level)) {
                        v.work = 0
                        val f = nearestFire(tiles, v.tile, out)
                        if (f >= 0) out.add(f) else {
                            // nothing left here: drive on to the next fire, or leave
                            val next = routeToFire(tiles, listOf(v.tile), out, null)
                            if (next != null && next.size > 1) { v.path = next; v.at = 0 } else done.add(v)
                        }
                    }
                } else if (monster < 0 || distance(v.tile, monster) > POLICE_REACH) {
                    done.add(v)                 // the monster moved on: send a car again
                }
            }
            vehicles.removeAll(done)
            if (monster >= 0 && ++sinceAttack >= 8) {
                sinceAttack = 0
                val cars = vehicles.count { it.kind == VEHICLE_POLICE && distance(it.tile, monster) <= POLICE_REACH }
                monsterDamage += cars * (if (policeLevel >= 3) 4 else 2)
                if (monsterDamage >= MONSTER_STRENGTH) {
                    repel = true
                    monsterDamage = 0
                    vehicles.removeAll { it.kind == VEHICLE_POLICE }
                }
            }
        }
        return StepResult(out, repel, dispatched)
    }

    fun ticksPerTile(level: Int) = when (level) { 1 -> 6; 2 -> 4; else -> 3 }
    private fun workTicks(level: Int) = when (level) { 1 -> 8; 2 -> 5; else -> 3 }

    private fun distance(a: Int, b: Int) =
        maxOf(kotlin.math.abs(a / MAP_ROWS - b / MAP_ROWS), kotlin.math.abs(a % MAP_ROWS - b % MAP_ROWS))

    private fun tileAt(tiles: ShortArray, i: Int) = tiles[i].toInt() and 0x03FF

    private fun nearestFire(tiles: ShortArray, from: Int, skip: List<Int>): Int {
        val cx = from / MAP_ROWS; val cy = from % MAP_ROWS
        for (r in 0..FIRE_REACH) for (x in cx - r..cx + r) for (y in cy - r..cy + r) {
            if (x !in 0 until MAP_COLS || y !in 0 until MAP_ROWS) continue
            val i = x * MAP_ROWS + y
            if (distance(i, from) == r && isFireTile(tileAt(tiles, i)) && i !in skip) return i
        }
        return -1
    }

    private fun stations(tiles: ShortArray, centre: Int) =
        (0 until MAP_COLS * MAP_ROWS).filter { tileAt(tiles, it) == centre }

    /** Road tiles that touch the 3x3 station. */
    private fun exits(tiles: ShortArray, station: Int): List<Int> {
        val cx = station / MAP_ROWS; val cy = station % MAP_ROWS
        val out = ArrayList<Int>()
        for (d in -1..1) for ((x, y) in listOf(cx + d to cy - 2, cx + d to cy + 2, cx - 2 to cy + d, cx + 2 to cy + d)) {
            if (x in 0 until MAP_COLS && y in 0 until MAP_ROWS && isRoadTile(tileAt(tiles, x * MAP_ROWS + y)))
                out.add(x * MAP_ROWS + y)
        }
        return out
    }

    /** Shortest road path from any of `from` to the first road tile that satisfies `goal`. */
    private fun route(tiles: ShortArray, from: List<Int>, goal: (Int) -> Boolean): IntArray? {
        val prev = IntArray(MAP_COLS * MAP_ROWS) { -2 }
        val queue = IntArray(MAP_COLS * MAP_ROWS)
        var head = 0; var tail = 0
        for (s in from) if (prev[s] == -2) { prev[s] = -1; queue[tail++] = s }
        while (head < tail) {
            val i = queue[head++]
            if (goal(i)) {
                val path = ArrayList<Int>()
                var p = i
                while (p >= 0) { path.add(p); p = prev[p] }
                path.reverse()
                return path.toIntArray()
            }
            val x = i / MAP_ROWS; val y = i % MAP_ROWS
            fun visit(nx: Int, ny: Int) {
                if (nx !in 0 until MAP_COLS || ny !in 0 until MAP_ROWS) return
                val n = nx * MAP_ROWS + ny
                if (prev[n] == -2 && isRoadTile(tileAt(tiles, n))) { prev[n] = i; queue[tail++] = n }
            }
            visit(x - 1, y); visit(x + 1, y); visit(x, y - 1); visit(x, y + 1)
        }
        return null
    }

    /** Vehicles per station: one per level. */
    private fun free(kind: Int, station: Int, level: Int) =
        level - vehicles.count { it.kind == kind && it.station == station }

    /** Road tiles within `radius` of a fire that is not in `skip`, or null when nothing burns. */
    private fun fireZone(tiles: ShortArray, radius: Int, skip: List<Int>): BooleanArray? {
        var zone: BooleanArray? = null
        for (i in 0 until MAP_COLS * MAP_ROWS) {
            if (!isFireTile(tileAt(tiles, i)) || i in skip) continue
            val z = zone ?: BooleanArray(MAP_COLS * MAP_ROWS).also { zone = it }
            val fx = i / MAP_ROWS; val fy = i % MAP_ROWS
            for (x in maxOf(0, fx - radius)..minOf(MAP_COLS - 1, fx + radius))
                for (y in maxOf(0, fy - radius)..minOf(MAP_ROWS - 1, fy + radius)) z[x * MAP_ROWS + y] = true
        }
        return zone
    }

    /** Path to a fire: right next to it if a road goes there, else as close as a hose reaches. */
    private fun routeToFire(tiles: ShortArray, from: List<Int>, skip: List<Int>, self: Vehicle?): IntArray? {
        for (radius in intArrayOf(2, FIRE_REACH)) {
            val zone = fireZone(tiles, radius, skip) ?: return null
            val path = route(tiles, from) { road ->
                // at most two trucks on the same patch of fire
                zone[road] && vehicles.count {
                    it !== self && it.kind == VEHICLE_FIRE && distance(it.path.last(), road) <= FIRE_REACH
                } < 2
            }
            if (path != null) return path
        }
        return null
    }

    private fun dispatchFire(tiles: ShortArray, level: Int): Boolean {
        if ((0 until MAP_COLS * MAP_ROWS).none { isFireTile(tileAt(tiles, it)) }) return false
        var sent = false
        for (s in stations(tiles, FIRE_STATION_CENTRE)) {
            if (free(VEHICLE_FIRE, s, level) <= 0) continue
            val from = exits(tiles, s)
            if (from.isEmpty()) continue
            val path = routeToFire(tiles, from, emptyList(), null) ?: continue
            vehicles.add(Vehicle(VEHICLE_FIRE, s, path))     // one per station per round
            sent = true
        }
        return sent
    }

    private fun dispatchPolice(tiles: ShortArray, level: Int, monster: Int): Boolean {
        var sent = false
        for (s in stations(tiles, POLICE_STATION_CENTRE)) {
            if (free(VEHICLE_POLICE, s, level) <= 0) continue
            val from = exits(tiles, s)
            if (from.isEmpty()) continue
            val path = route(tiles, from) { distance(it, monster) <= POLICE_REACH - 2 } ?: continue
            vehicles.add(Vehicle(VEHICLE_POLICE, s, path))
            sent = true
        }
        return sent
    }
}
