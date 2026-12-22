package io.github.niwanowa.aiusage

import org.json.JSONObject
import java.time.Instant

data class UsageWindow(val id: String, val used: Double, val resetsAt: Instant?)

data class ServiceUsage(val checkedAt: Instant, val windows: List<UsageWindow>)

data class MuseUsage(
    val receivedAt: Instant,
    val used: Double,
    val resetsAt: Instant?,
    val extraTokensLeft: Long?,
    val extraUsed: Double?,
)

/** Worker の応答。[serverNow] は応答を作った時刻 */
data class Usage(
    val serverNow: Instant,
    val pcReceivedAt: Instant?,
    val services: Map<String, ServiceUsage>,
    val muse: MuseUsage?,
)

/** 形が違えば例外を投げる */
fun parseUsage(json: String): Usage {
    val root = JSONObject(json)
    require(root.getInt("v") == 1)
    val pc = root.optJSONObject("pc")
    val services = pc?.getJSONObject("services")
    return Usage(
        serverNow = root.instant("now"),
        pcReceivedAt = pc?.instant("receivedAt"),
        services = services?.keys()?.asSequence()?.associateWith { parseService(services.getJSONObject(it)) }.orEmpty(),
        muse = root.optJSONObject("muse")?.let {
            MuseUsage(
                receivedAt = it.instant("receivedAt"),
                used = it.getDouble("used"),
                resetsAt = it.instantOrNull("resetsAt"),
                extraTokensLeft = if (it.isNull("extraTokensLeft")) null else it.getLong("extraTokensLeft"),
                extraUsed = if (it.isNull("extraUsed")) null else it.getDouble("extraUsed"),
            )
        },
    )
}

private fun parseService(json: JSONObject): ServiceUsage {
    val windows = json.getJSONArray("windows")
    return ServiceUsage(
        checkedAt = json.instant("checkedAt"),
        windows = List(windows.length()) { i ->
            val window = windows.getJSONObject(i)
            UsageWindow(window.getString("id"), window.getDouble("used"), window.instantOrNull("resetsAt"))
        },
    )
}

private fun JSONObject.instant(name: String) = Instant.parse(getString(name))

private fun JSONObject.instantOrNull(name: String) = if (isNull(name)) null else instant(name)
