package com.fanqie.media.source
import java.util.Collections
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
class DeadSourcePolicy(
    val config: DeadPolicyConfig = DeadPolicyConfig(),
    private val localAlive: MutableSet<String> = Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>()),) {
    private val cooldownUntil = ConcurrentHashMap<String, Long>()
    private val triesThisSwitch = AtomicInteger(0)
    private val deadTryCount = AtomicInteger(0)
    private val deadOkCount = AtomicInteger(0)
    private val deadSkipCooldownCount = AtomicInteger(0)
    private val deadSkipLimitCount = AtomicInteger(0)
    private val degradedTryCount = AtomicInteger(0)
    private val degradedOkCount = AtomicInteger(0)
    private val degradedSkipCooldownCount = AtomicInteger(0)
    private val degradedSkipLimitCount = AtomicInteger(0)
    private val frozenSkipCount = AtomicInteger(0)
    val localAliveUrls: Set<String> get() = localAlive
    fun isLocallyAlive(url: String): Boolean = url in localAlive
    fun beginSwitch() { triesThisSwitch.set(0) }
    fun decide(url: String, nowElapsedMs: Long, lastResort: Boolean = false): DeadDecision {
        if (triesThisSwitch.get() >= config.maxTriesPerSwitch) { return DeadDecision.SKIP_LIMIT }
        if (!lastResort && isCoolingDown(url, nowElapsedMs)) { return DeadDecision.SKIP_COOLDOWN }
        return DeadDecision.ALLOW
    }
    fun shouldIgnoreBreaker(allDead: Boolean): Boolean = allDead && triesThisSwitch.get() == 0
    fun onDeadTry(url: String) {
        triesThisSwitch.incrementAndGet()
        deadTryCount.incrementAndGet()
        cooldownUntil.remove(url)
    }
    fun onDeadOk(url: String) { deadOkCount.incrementAndGet(); markLocallyAlive(url) }
    fun onDeadFailure(url: String, nowElapsedMs: Long) { cooldownUntil[url] = nowElapsedMs + config.cooldownMs }
    fun onAdvisedTry(url: String, state: SourceState) {
        when (requireAdvised(state)) { SourceState.DEGRADED -> onDegradedTry(url); else -> onDeadTry(url) }
    }
    fun onAdvisedOk(url: String, state: SourceState) {
        when (requireAdvised(state)) { SourceState.DEGRADED -> onDegradedOk(url); else -> onDeadOk(url) }
    }
    fun onAdvisedFailure(url: String, nowElapsedMs: Long, state: SourceState) {
        when (requireAdvised(state)) { SourceState.DEGRADED -> onDegradedFailure(url, nowElapsedMs); else -> onDeadFailure(url, nowElapsedMs) }
    }
    fun onAdvisedSkipCooldown(state: SourceState) {
        when (requireAdvised(state)) { SourceState.DEGRADED -> degradedSkipCooldownCount.incrementAndGet(); else -> deadSkipCooldownCount.incrementAndGet() }
    }
    fun onAdvisedSkipLimit(state: SourceState) {
        when (requireAdvised(state)) { SourceState.DEGRADED -> degradedSkipLimitCount.incrementAndGet(); else -> deadSkipLimitCount.incrementAndGet() }
    }
    fun onDegradedTry(url: String) {
        triesThisSwitch.incrementAndGet()
        degradedTryCount.incrementAndGet()
        cooldownUntil.remove(url)
    }
    fun onDegradedOk(url: String) { degradedOkCount.incrementAndGet(); markLocallyAlive(url) }
    fun onDegradedFailure(url: String, nowElapsedMs: Long) { cooldownUntil[url] = nowElapsedMs + config.cooldownMs }
    private fun requireAdvised(state: SourceState): SourceState {
        require(state == SourceState.DEAD || state == SourceState.DEGRADED) { "state $state is not an advised source state" }
        return state
    }
    fun markLocallyAlive(url: String) { localAlive.add(url); cooldownUntil.remove(url) }
    fun isCoolingDown(url: String, nowElapsedMs: Long): Boolean {
        val until = cooldownUntil[url] ?: return false
        if (nowElapsedMs >= until) { cooldownUntil.remove(url, until); return false }
        return true
    }
    fun onDeadSkipCooldown() { deadSkipCooldownCount.incrementAndGet() }
    fun onDeadSkipLimit() { deadSkipLimitCount.incrementAndGet() }
    fun onFrozenSkips(count: Int) { if (count > 0) frozenSkipCount.addAndGet(count) }
    fun stats(): DeadPolicyStats = DeadPolicyStats(
        deadTry = deadTryCount.get(), deadOk = deadOkCount.get(), deadSkipCooldown = deadSkipCooldownCount.get(),
        deadSkipLimit = deadSkipLimitCount.get(), frozenSkip = frozenSkipCount.get(), degradedTry = degradedTryCount.get(),
        degradedOk = degradedOkCount.get(), degradedSkipCooldown = degradedSkipCooldownCount.get(), degradedSkipLimit = degradedSkipLimitCount.get())
    companion object { fun production(): DeadSourcePolicy = DeadSourcePolicy() }
}
enum class DeadDecision {
    ALLOW,
    SKIP_COOLDOWN,
    SKIP_LIMIT,
}
data class DeadPolicyConfig(val cooldownMs: Long = DEFAULT_COOLDOWN_MS, val maxTriesPerSwitch: Int = DEFAULT_MAX_TRIES_PER_SWITCH) {
    init {
        require(cooldownMs >= 0L) { "cooldownMs must be >= 0" }
        require(maxTriesPerSwitch >= 1) { "maxTriesPerSwitch must be >= 1" }
    }
    companion object { const val DEFAULT_COOLDOWN_MS = 10L * 60L * 1_000L; const val DEFAULT_MAX_TRIES_PER_SWITCH = 1 }
}
data class DeadPolicyStats(
    val deadTry: Int, val deadOk: Int, val deadSkipCooldown: Int, val deadSkipLimit: Int, val frozenSkip: Int, val degradedTry: Int = 0,
    val degradedOk: Int = 0, val degradedSkipCooldown: Int = 0, val degradedSkipLimit: Int = 0) {
    val successRate: Double
        get() = if (deadTry <= 0) 0.0 else deadOk.toDouble() / deadTry.toDouble()
    val degradedSuccessRate: Double
        get() = if (degradedTry <= 0) 0.0 else degradedOk.toDouble() / degradedTry.toDouble()
    fun line(reason: String): String = "SRC_DEAD_STATS dead_try=$deadTry dead_ok=$deadOk " + "dead_skip_cooldown=$deadSkipCooldown dead_skip_limit=$deadSkipLimit " +
        "frozen_skip=$frozenSkip degraded_try=$degradedTry degraded_ok=$degradedOk " + "degraded_skip_cooldown=$degradedSkipCooldown " +
        "degraded_skip_limit=$degradedSkipLimit success_rate=" + String.format(Locale.US, "%.3f", successRate) + " degraded_success_rate=" +
        String.format(Locale.US, "%.3f", degradedSuccessRate) + " reason=$reason"
}
