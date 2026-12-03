package com.alan.ripdpi.core

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.telephony.TelephonyManager
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

data class CarrierVectorStat(
    val carrierKey: String,
    val vectorId: String,
    val cleanIp: String = "",
    val successes: Int = 0,
    val failures: Int = 0,
    val avgLatencyMs: Int = 0,
    val lastSuccessMs: Long = 0L
) {
    val totalAttempts: Int get() = (successes + failures).coerceAtLeast(1)
    val successRatePct: Int get() = ((successes * 100) / totalAttempts).coerceIn(0, 100)
    val learningScore: Double
        get() {
            val rate = successes.toDouble() / (successes + failures + 1.2)
            val latencyBonus = (450.0 - avgLatencyMs.coerceIn(30, 450)) / 900.0
            val recencyBonus = if (System.currentTimeMillis() - lastSuccessMs < 72L * 3600_000L) 0.15 else 0.0
            return rate * 2.0 + latencyBonus + recencyBonus
        }
}

data class CarrierLearningSummary(
    val currentCarrier: String = "UNKNOWN",
    val topVectors: List<String> = emptyList(),
    val bestCleanIp: String = "",
    val totalLearnedEntries: Int = 0
)

/**
 * Operator-aware auto-learning cache:
 * Remembers which (Vector + Clean IP) achieved the highest success rate and lowest latency
 * per Iranian carrier (MCI, Irancell, Rightel, TCI/WiFi, Shatel, MobinNet) so future connections
 * succeed on the very first attempt!
 */
object AlanCarrierMemory {
    private val lock = Any()
    private val statsMap = ConcurrentHashMap<String, CarrierVectorStat>()
    @Volatile private var dbFile: File? = null
    @Volatile private var loaded = false

    fun init(context: Context) {
        synchronized(lock) {
            if (loaded) return
            val f = File(context.applicationContext.filesDir, "alan_carrier_memory.json")
            dbFile = f
            loadFromDiskLocked(f)
            loaded = true
        }
    }

    fun detectCurrentCarrier(context: Context): String {
        return try {
            val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            val activeNet = cm?.activeNetwork
            val caps = if (activeNet != null) cm.getNetworkCapabilities(activeNet) else null

            if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                return "WIFI"
            }

            val tm = context.applicationContext.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
            val rawOp = (tm?.networkOperatorName.orEmpty() + " " + tm?.simOperatorName.orEmpty()).lowercase(Locale.US)
            val mccMnc = tm?.networkOperator.orEmpty()

            when {
                mccMnc == "43211" || rawOp.contains("mci") || rawOp.contains("ir-mci") || rawOp.contains("hamrah") || rawOp.contains("tci") -> "MCI"
                mccMnc == "43235" || rawOp.contains("irancell") || rawOp.contains("mtn") -> "IRANCELL"
                mccMnc == "43220" || rawOp.contains("rightel") || rawOp.contains("righ") -> "RIGHTEL"
                rawOp.contains("shatel") -> "SHATEL"
                rawOp.contains("mobin") -> "MOBINNET"
                rawOp.contains("samantel") -> "SAMANTEL"
                mccMnc.isNotBlank() -> "CELL_$mccMnc"
                else -> "DEFAULT"
            }
        } catch (_: Throwable) {
            "DEFAULT"
        }
    }

    fun carrierPersianLabel(key: String): String = when (key.uppercase(Locale.US)) {
        "MCI" -> "همراه اول (MCI)"
        "IRANCELL" -> "ایرانسل (MTN)"
        "RIGHTEL" -> "رایتل (Rightel)"
        "SHATEL" -> "شاتل موبایل"
        "MOBINNET" -> "مبین‌نت"
        "WIFI" -> "وای‌فای / مخابرات"
        else -> key
    }

    fun recordSuccess(context: Context, vectorId: String, latencyMs: Int, cleanIp: String = "") {
        if (vectorId.isBlank() || vectorId.equals("AUTO", true)) return
        init(context)
        val carrier = detectCurrentCarrier(context)
        val ip = cleanIp.trim()
        val key = "$carrier|$vectorId"
        val now = System.currentTimeMillis()
        synchronized(lock) {
            val prev = statsMap[key]
            val newSucc = (prev?.successes ?: 0) + 1
            val newAvg = if (prev == null || prev.avgLatencyMs <= 0) {
                latencyMs.coerceAtLeast(1)
            } else {
                ((prev.avgLatencyMs * 3 + latencyMs.coerceAtLeast(1)) / 4)
            }
            statsMap[key] = CarrierVectorStat(
                carrierKey = carrier,
                vectorId = vectorId,
                cleanIp = ip.ifBlank { prev?.cleanIp.orEmpty() },
                successes = newSucc,
                failures = prev?.failures ?: 0,
                avgLatencyMs = newAvg,
                lastSuccessMs = now
            )
            saveToDiskLocked()
        }
    }

    fun recordFailure(context: Context, vectorId: String) {
        if (vectorId.isBlank() || vectorId.equals("AUTO", true)) return
        init(context)
        val carrier = detectCurrentCarrier(context)
        val key = "$carrier|$vectorId"
        synchronized(lock) {
            val prev = statsMap[key]
            statsMap[key] = CarrierVectorStat(
                carrierKey = carrier,
                vectorId = vectorId,
                cleanIp = prev?.cleanIp.orEmpty(),
                successes = prev?.successes ?: 0,
                failures = (prev?.failures ?: 0) + 1,
                avgLatencyMs = prev?.avgLatencyMs ?: 0,
                lastSuccessMs = prev?.lastSuccessMs ?: 0L
            )
            saveToDiskLocked()
        }
    }

    fun getTopVectorIdsForCarrier(carrier: String, limit: Int = 5): List<String> {
        return statsMap.values
            .filter { it.carrierKey == carrier && it.successes > 0 }
            .sortedByDescending { it.learningScore }
            .take(limit)
            .map { it.vectorId }
    }

    fun getBestCleanIpForCarrier(carrier: String): String {
        return statsMap.values
            .filter { it.carrierKey == carrier && it.successes > 0 && it.cleanIp.isNotBlank() }
            .sortedByDescending { it.learningScore }
            .firstOrNull()
            ?.cleanIp
            .orEmpty()
    }

    fun getSummary(context: Context): CarrierLearningSummary {
        init(context)
        val carrier = detectCurrentCarrier(context)
        val ranked = statsMap.values
            .filter { it.carrierKey == carrier && it.successes > 0 }
            .sortedByDescending { it.learningScore }
        val topLabels = ranked.take(3).map {
            "${it.vectorId} (${it.successRatePct}% • ${it.avgLatencyMs}ms)"
        }
        val bestIp = ranked.firstOrNull { it.cleanIp.isNotBlank() }?.cleanIp.orEmpty()
        return CarrierLearningSummary(
            currentCarrier = carrier,
            topVectors = topLabels,
            bestCleanIp = bestIp,
            totalLearnedEntries = statsMap.size
        )
    }

    private fun loadFromDiskLocked(file: File) {
        if (!file.exists()) return
        try {
            val arr = JSONArray(file.readText(Charsets.UTF_8))
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val c = o.optString("c", "")
                val v = o.optString("v", "")
                if (c.isBlank() || v.isBlank()) continue
                statsMap["$c|$v"] = CarrierVectorStat(
                    carrierKey = c,
                    vectorId = v,
                    cleanIp = o.optString("ip", ""),
                    successes = o.optInt("s", 0),
                    failures = o.optInt("f", 0),
                    avgLatencyMs = o.optInt("ms", 0),
                    lastSuccessMs = o.optLong("t", 0L)
                )
            }
        } catch (_: Throwable) {
        }
    }

    private fun saveToDiskLocked() {
        val f = dbFile ?: return
        try {
            val arr = JSONArray()
            statsMap.values
                .sortedByDescending { it.lastSuccessMs }
                .take(120)
                .forEach { st ->
                    arr.put(
                        JSONObject().apply {
                            put("c", st.carrierKey)
                            put("v", st.vectorId)
                            put("ip", st.cleanIp)
                            put("s", st.successes)
                            put("f", st.failures)
                            put("ms", st.avgLatencyMs)
                            put("t", st.lastSuccessMs)
                        }
                    )
                }
            f.writeText(arr.toString(), Charsets.UTF_8)
        } catch (_: Throwable) {
        }
    }
}
