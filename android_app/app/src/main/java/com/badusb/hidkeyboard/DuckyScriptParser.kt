package com.badusb.hidkeyboard

import android.util.Log
import java.util.concurrent.TimeUnit

data class ScriptCommand(
    val type: CommandType,
    val value: String = "",
    val delay: Int = 0
)

enum class CommandType {
    DELAY,
    STRING,
    ENTER,
    GUI,  // Windows key
    REM,  // Comment
    UNKNOWN
}

class DuckyScriptParser {
    private val TAG = "DuckyScriptParser"
    
    fun parse(script: String): List<ScriptCommand> {
        val commands = mutableListOf<ScriptCommand>()
        val lines = script.lines()
        
        for (line in lines) {
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("REM", ignoreCase = true)) {
                continue
            }
            
            val command = parseLine(trimmed)
            if (command != null) {
                commands.add(command)
            }
        }
        
        return commands
    }
    
    private fun parseLine(line: String): ScriptCommand? {
        val upper = line.uppercase()
        
        when {
            upper.startsWith("DELAY ") -> {
                val delay = line.substring(6).trim().toIntOrNull() ?: 0
                return ScriptCommand(CommandType.DELAY, delay = delay)
            }
            upper.startsWith("STRING ") -> {
                val text = line.substring(7)
                return ScriptCommand(CommandType.STRING, value = text)
            }
            upper == "ENTER" -> {
                return ScriptCommand(CommandType.ENTER)
            }
            upper.startsWith("GUI ") -> {
                val key = line.substring(4).trim()
                if (key.length == 1) {
                    return ScriptCommand(CommandType.GUI, value = key)
                } else {
                    Log.w(TAG, "GUI with multi-char not supported: $key")
                    return ScriptCommand(CommandType.GUI)
                }
            }
            upper == "GUI" -> {
                return ScriptCommand(CommandType.GUI)
            }
            else -> {
                Log.w(TAG, "Unknown command: $line")
                return null
            }
        }
    }
}
