package core.security.sentinel

data class CommandResult(val exitCode: Int, val stdout: String = "", val stderr: String = "")

fun interface CommandExecutor {
    fun run(command: List<String>): CommandResult
}

class ProcessCommandExecutor : CommandExecutor {
    override fun run(command: List<String>): CommandResult {
        val proc = ProcessBuilder(command).redirectErrorStream(true).start()
        val out = proc.inputStream.bufferedReader().readText()
        val code = proc.waitFor()
        return CommandResult(code, out)
    }
}

class DryRunCommandExecutor : CommandExecutor {
    val executedCommands = mutableListOf<List<String>>()
    override fun run(command: List<String>): CommandResult {
        executedCommands.add(command)
        return CommandResult(0, "DRY_RUN_OK")
    }
}

interface PlatformNetworkBackend {
    fun blockDevice(deviceId: String, ipAddress: String, port: Int? = null): Boolean
    fun unblockDevice(deviceId: String): Boolean
    fun applyQoS(deviceId: String, priority: QoSPriority, throttleBackup: Boolean = false): Boolean
    fun configureLocalDns(listenPort: Int = 53): Boolean

    companion object {
        fun detect(executor: CommandExecutor = ProcessCommandExecutor()): PlatformNetworkBackend {
            val os = System.getProperty("os.name").lowercase()
            return when {
                os.contains("win") -> WindowsNetworkBackend(executor)
                os.contains("mac") -> MacOsNetworkBackend(executor)
                else -> LinuxNetworkBackend(executor)
            }
        }
    }
}

class WindowsNetworkBackend(private val executor: CommandExecutor = ProcessCommandExecutor()) : PlatformNetworkBackend {
    override fun blockDevice(deviceId: String, ipAddress: String, port: Int?): Boolean {
        val portArgs = if (port != null) listOf("protocol=TCP", "localport=$port") else emptyList()
        val cmd = listOf(
            "netsh", "advfirewall", "firewall", "add", "rule",
            "name=AuraSentinel_Block_$deviceId", "dir=in", "action=block", "remoteip=$ipAddress"
        ) + portArgs
        return executor.run(cmd).exitCode == 0
    }

    override fun unblockDevice(deviceId: String): Boolean =
        executor.run(listOf("netsh", "advfirewall", "firewall", "delete", "rule", "name=AuraSentinel_Block_$deviceId")).exitCode == 0

    override fun applyQoS(deviceId: String, priority: QoSPriority, throttleBackup: Boolean): Boolean {
        val dscp = when (priority) {
            QoSPriority.REALTIME_CONTROL -> 48
            QoSPriority.REALTIME_AUDIO -> 46
            QoSPriority.VIDEO_STREAM -> 34
            QoSPriority.BACKGROUND_BACKUP -> if (throttleBackup) 8 else 10
        }
        val cmd = listOf(
            "powershell", "-NoProfile", "-Command",
            "New-NetQosPolicy -Name 'AuraSentinel_$deviceId' -DSCPAction $dscp -ErrorAction SilentlyContinue"
        )
        return executor.run(cmd).exitCode == 0
    }

    override fun configureLocalDns(listenPort: Int): Boolean =
        executor.run(listOf("netsh", "interface", "ip", "set", "dns", "name=Ethernet", "static", "127.0.0.1")).exitCode == 0
}

class LinuxNetworkBackend(private val executor: CommandExecutor = ProcessCommandExecutor()) : PlatformNetworkBackend {
    override fun blockDevice(deviceId: String, ipAddress: String, port: Int?): Boolean {
        executor.run(listOf("nft", "add", "table", "inet", "aura_sentinel"))
        val rule = if (port != null) {
            listOf("nft", "add", "rule", "inet", "aura_sentinel", "input", "ip", "saddr", ipAddress, "tcp", "dport", "$port", "drop")
        } else {
            listOf("nft", "add", "rule", "inet", "aura_sentinel", "input", "ip", "saddr", ipAddress, "drop")
        }
        return executor.run(rule).exitCode == 0
    }

    override fun unblockDevice(deviceId: String): Boolean =
        executor.run(listOf("nft", "flush", "table", "inet", "aura_sentinel")).exitCode == 0

    override fun applyQoS(deviceId: String, priority: QoSPriority, throttleBackup: Boolean): Boolean {
        val rate = when (priority) {
            QoSPriority.REALTIME_CONTROL -> "50mbit"
            QoSPriority.REALTIME_AUDIO -> "100mbit"
            QoSPriority.VIDEO_STREAM -> "250mbit"
            QoSPriority.BACKGROUND_BACKUP -> if (throttleBackup) "10mbit" else "100mbit"
        }
        return executor.run(listOf("tc", "qdisc", "replace", "dev", "eth0", "root", "fq_codel", "target", "5ms")).exitCode == 0 &&
            executor.run(listOf("tc", "class", "replace", "dev", "eth0", "parent", "1:", "classid", "1:10", "htb", "rate", rate)).exitCode == 0
    }

    override fun configureLocalDns(listenPort: Int): Boolean =
        executor.run(listOf("resolvectl", "dns", "eth0", "127.0.0.1")).exitCode == 0
}

class MacOsNetworkBackend(private val executor: CommandExecutor = ProcessCommandExecutor()) : PlatformNetworkBackend {
    override fun blockDevice(deviceId: String, ipAddress: String, port: Int?): Boolean {
        val rule = if (port != null) {
            "block drop quick from $ipAddress to any port $port"
        } else {
            "block drop quick from $ipAddress to any"
        }
        return executor.run(listOf("pfctl", "-a", "com.aurasystems.sentinel", "-f", "-", rule)).exitCode == 0
    }

    override fun unblockDevice(deviceId: String): Boolean =
        executor.run(listOf("pfctl", "-a", "com.aurasystems.sentinel", "-F", "rules")).exitCode == 0

    override fun applyQoS(deviceId: String, priority: QoSPriority, throttleBackup: Boolean): Boolean {
        val queue = when (priority) {
            QoSPriority.REALTIME_CONTROL -> "q_control"
            QoSPriority.REALTIME_AUDIO -> "q_realtime"
            QoSPriority.VIDEO_STREAM -> "q_video"
            QoSPriority.BACKGROUND_BACKUP -> if (throttleBackup) "q_bulk_throttled" else "q_bulk"
        }
        return executor.run(listOf("pfctl", "-a", "com.aurasystems.sentinel", "-s", "queue", queue)).exitCode == 0
    }

    override fun configureLocalDns(listenPort: Int): Boolean =
        executor.run(listOf("networksetup", "-setdnsservers", "Wi-Fi", "127.0.0.1")).exitCode == 0
}
