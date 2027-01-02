package com.xiaomi.settings.kernelmanager.data

import android.content.Context
import android.util.Log

private const val TAG = "KernelManager"

class KernelRepository(context: Context) : KernelDataSource {
    private val prefs = KernelPreferences(context.applicationContext)
    private val config = KernelConfigLoader.load()

    override val clusters: List<CpuCluster> = config.clusters
    override val gpu: GpuInfo? = config.gpu
    override val applyOnBoot: Boolean
        get() = prefs.applyOnBoot

    override fun readCpuCurrent(cluster: CpuCluster): Long? = Sysfs.readLong(cluster.currentPath)

    override fun readCpuMin(cluster: CpuCluster): Long? = Sysfs.readLong(cluster.minPath)

    override fun readCpuMax(cluster: CpuCluster): Long? = Sysfs.readLong(cluster.maxPath)

    override fun readCpuGovernor(cluster: CpuCluster): String? = Sysfs.readText(cluster.governorPath)

    override fun storedCpuMin(cluster: CpuCluster): Long? = prefs.wantCpuMin(cluster.id)

    override fun storedCpuMax(cluster: CpuCluster): Long? = prefs.wantCpuMax(cluster.id)

    override fun storedGpuMin(): Long? = prefs.wantGpuMin()

    override fun storedGpuMax(): Long? = prefs.wantGpuMax()

    private fun CpuCluster.hardwareMin(): Long? =
        frequencies.firstOrNull() ?: Sysfs.readLong(minPath)

    private fun CpuCluster.hardwareMax(): Long? =
        frequencies.lastOrNull() ?: Sysfs.readLong(maxPath)

    private fun GpuInfo.hardwareMin(): Long? =
        frequencies.firstOrNull() ?: Sysfs.readLong(minPath)?.div(1000)

    private fun GpuInfo.hardwareMax(): Long? =
        frequencies.lastOrNull() ?: Sysfs.readLong(maxPath)?.div(1000)

    override fun readGpuCurrent(gpu: GpuInfo): Long? = Sysfs.readLong(gpu.currentPath)?.div(1000)

    override fun readGpuUsage(gpu: GpuInfo): Int? {
        val path = gpu.usagePath ?: return null
        return Sysfs.readInt(path)?.coerceIn(0, 100)
    }

    override fun readGpuMin(gpu: GpuInfo): Long? = Sysfs.readLong(gpu.minPath)?.div(1000)

    override fun readGpuMax(gpu: GpuInfo): Long? = Sysfs.readLong(gpu.maxPath)?.div(1000)

    override fun applyCpuRange(cluster: CpuCluster, min: Long, max: Long): WriteResult {
        if (min > max) {
            return WriteResult.Failure("Minimum frequency cannot exceed maximum.")
        }
        if (cluster.frequencies.isNotEmpty() && (min !in cluster.frequencies || max !in cluster.frequencies)) {
            return WriteResult.Failure("Selected frequency is not available.")
        }

        captureCpuDefaults(cluster)
        val currentMin = Sysfs.readLong(cluster.minPath)
        val result = applyRange(
            minPath = cluster.minPath,
            maxPath = cluster.maxPath,
            currentMin = currentMin,
            desiredMin = min,
            desiredMax = max,
        )
        if (result == WriteResult.Success) {
            prefs.putWantCpu(cluster.id, min, max)
        }
        return result
    }

    override fun applyCpuGovernor(cluster: CpuCluster, governor: String): WriteResult {
        if (cluster.governors.isNotEmpty() && governor !in cluster.governors) {
            return WriteResult.Failure("Selected governor is not available.")
        }

        captureCpuDefaults(cluster)
        val result = Sysfs.write(cluster.governorPath, governor)
        if (result == WriteResult.Success) {
            prefs.putWantCpuGovernor(cluster.id, governor)
        }
        return result
    }

    override fun applyGpuRange(gpu: GpuInfo, min: Long, max: Long): WriteResult {
        // Kernels whose devfreq governor ignores min_freq only use max_freq.
        // Normalize the stored floor to the hardware minimum so stale saved
        // values cannot block writes or get applied to min_freq.
        val effectiveMin = if (gpu.minAdjustable) {
            min
        } else {
            gpu.frequencies.firstOrNull() ?: min
        }
        if (effectiveMin > max) {
            return WriteResult.Failure("Minimum frequency cannot exceed maximum.")
        }
        if (gpu.frequencies.isNotEmpty() &&
            (effectiveMin !in gpu.frequencies || max !in gpu.frequencies)
        ) {
            return WriteResult.Failure("Selected frequency is not available.")
        }
        if (!gpu.writable) {
            return WriteResult.Failure("GPU frequency is not writable on this kernel.")
        }

        captureGpuDefaults(gpu)
        val currentMin = if (gpu.minAdjustable) Sysfs.readLong(gpu.minPath) else null
        val result = applyRange(
            minPath = if (gpu.minAdjustable) gpu.minPath else null,
            maxPath = gpu.maxPath,
            currentMin = currentMin,
            desiredMin = effectiveMin * 1000,
            desiredMax = max * 1000,
        )
        if (result == WriteResult.Success) {
            prefs.putWantGpu(effectiveMin, max)
        }
        return result
    }

    override fun setApplyOnBoot(enabled: Boolean) {
        if (enabled) {
            // Capture the pre-change values before the first boot-time write can replace them.
            clusters.forEach(::captureCpuDefaults)
            gpu?.let(::captureGpuDefaults)

            clusters.forEach { cluster ->
                val storedMin = prefs.wantCpuMin(cluster.id)
                val storedMax = prefs.wantCpuMax(cluster.id)
                if (storedMin == null || storedMax == null) {
                    val min = storedMin ?: cluster.hardwareMin()
                    val max = storedMax ?: cluster.hardwareMax()
                    if (min != null && max != null) {
                        prefs.putWantCpu(cluster.id, min, max)
                    }
                }
                if (prefs.wantCpuGovernor(cluster.id) == null) {
                    Sysfs.readText(cluster.governorPath)?.let {
                        prefs.putWantCpuGovernor(cluster.id, it)
                    }
                }
            }
            gpu?.let { info ->
                val storedMin = prefs.wantGpuMin()
                val storedMax = prefs.wantGpuMax()
                if (storedMin == null || storedMax == null) {
                    val min = storedMin ?: info.hardwareMin()
                    val max = storedMax ?: info.hardwareMax()
                    if (min != null && max != null) {
                        prefs.putWantGpu(min, max)
                    }
                }
            }
        }
        prefs.applyOnBoot = enabled
    }

    override fun resetToDefaults(): WriteResult {
        var changed = false
        var firstFailure: WriteResult.Failure? = null

        clusters.forEach { cluster ->
            val min = cluster.hardwareMin() ?: prefs.defaultCpuMin(cluster.id)
            val max = cluster.hardwareMax() ?: prefs.defaultCpuMax(cluster.id)
            if (min != null && max != null) {
                changed = true
                val result = applyCpuRange(cluster, min, max)
                if (result is WriteResult.Failure && firstFailure == null) {
                    firstFailure = result
                }
            }
            prefs.defaultCpuGovernor(cluster.id)?.let { governor ->
                changed = true
                val result = applyCpuGovernor(cluster, governor)
                if (result is WriteResult.Failure && firstFailure == null) {
                    firstFailure = result
                }
            }
        }

        gpu?.let { info ->
            val min = info.hardwareMin() ?: prefs.defaultGpuMin()
            val max = info.hardwareMax() ?: prefs.defaultGpuMax()
            if (min != null && max != null) {
                changed = true
                val result = applyGpuRange(info, min, max)
                if (result is WriteResult.Failure && firstFailure == null) {
                    firstFailure = result
                }
            }
        }

        if (!changed) {
            return WriteResult.Failure("No defaults captured yet.")
        }
        return firstFailure ?: WriteResult.Success
    }

    override fun hasDefaults(): Boolean =
        clusters.any { it.frequencies.size >= 2 } ||
            (gpu?.frequencies?.size ?: 0) >= 2 ||
            prefs.hasAnyDefaults()

    fun applyStored(): WriteResult {
        if (!prefs.applyOnBoot) {
            return WriteResult.Success
        }

        var firstFailure: WriteResult.Failure? = null

        clusters.forEach { cluster ->
            val min = prefs.wantCpuMin(cluster.id) ?: cluster.hardwareMin()
            val max = prefs.wantCpuMax(cluster.id) ?: cluster.hardwareMax()
            if (min != null && max != null) {
                val result = applyCpuRange(cluster, min, max)
                if (result is WriteResult.Failure && firstFailure == null) {
                    firstFailure = result
                }
            }
            prefs.wantCpuGovernor(cluster.id)?.let { governor ->
                val result = applyCpuGovernor(cluster, governor)
                if (result is WriteResult.Failure && firstFailure == null) {
                    firstFailure = result
                }
            }
        }

        gpu?.let { info ->
            val min = prefs.wantGpuMin() ?: info.hardwareMin()
            val max = prefs.wantGpuMax() ?: info.hardwareMax()
            if (min != null && max != null) {
                val result = applyGpuRange(info, min, max)
                if (result is WriteResult.Failure && firstFailure == null) {
                    firstFailure = result
                }
            }
        }

        if (firstFailure == null) {
            Log.i(TAG, "Stored kernel values applied")
        } else {
            Log.w(TAG, "Stored kernel values partially applied: ${firstFailure.message}")
        }
        return firstFailure ?: WriteResult.Success
    }

    private fun captureCpuDefaults(cluster: CpuCluster) {
        prefs.putDefaultCpuIfAbsent(
            id = cluster.id,
            min = cluster.hardwareMin(),
            max = cluster.hardwareMax(),
            governor = Sysfs.readText(cluster.governorPath),
        )
    }

    private fun captureGpuDefaults(gpu: GpuInfo) {
        prefs.putDefaultGpuIfAbsent(
            min = gpu.hardwareMin(),
            max = gpu.hardwareMax(),
        )
    }

    private fun applyRange(
        minPath: String?,
        maxPath: String,
        currentMin: Long?,
        desiredMin: Long,
        desiredMax: Long,
    ): WriteResult {
        if (desiredMin > desiredMax) {
            return WriteResult.Failure("Minimum frequency cannot exceed maximum.")
        }

        // Always write the user's request. The live scaling_max_freq/max_freq
        // values can be lower than the stored request while thermal or power
        // QoS constraints are active, so comparing against them would skip
        // writes and leave an old, higher request behind.
        val writes = mutableListOf<Pair<String, Long>>()
        val lowerFloorFirst = minPath != null &&
            (currentMin == null || desiredMax < currentMin)

        if (lowerFloorFirst) {
            // Lower the floor before dropping the ceiling below the old floor.
            writes += minPath!! to desiredMin
            writes += maxPath to desiredMax
        } else {
            // Raise the ceiling before raising the floor.
            writes += maxPath to desiredMax
            if (minPath != null) {
                writes += minPath to desiredMin
            }
        }

        for ((path, value) in writes) {
            val result = Sysfs.write(path, value.toString())
            if (result is WriteResult.Failure) {
                return result
            }
        }
        return WriteResult.Success
    }
}
