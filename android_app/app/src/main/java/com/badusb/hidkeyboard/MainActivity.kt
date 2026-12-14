package com.badusb.hidkeyboard

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.util.Log
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.cardview.widget.CardView
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import android.os.SystemClock
import java.io.BufferedReader
import java.io.InputStreamReader

class MainActivity : AppCompatActivity() {
    private lateinit var btnLoadScript: Button
    private lateinit var btnRunScript: Button
    private lateinit var btnStopScript: Button
    private lateinit var tvScriptInfo: TextView
    private lateinit var tvScriptContent: TextView
    private lateinit var tvStatus: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var tvProgress: TextView
    private lateinit var cardProgress: CardView
    
    private var currentScript: String? = null
    private var scriptCommands: List<ScriptCommand> = emptyList()
    private var isRunning = false
    
    private val parser = DuckyScriptParser()
    private val keyInjector = KeyInjector(this)
    
    // Wake lock to keep CPU running when screen is off
    private var wakeLock: PowerManager.WakeLock? = null
    
    // Global coroutine scope that's NOT tied to Activity lifecycle
    // This ensures execution continues even when screen locks
    private val executionScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    
    companion object {
        private const val REQUEST_CODE_PICK_FILE = 1001
    }
    
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        
        // Keep screen on while app is open
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        
        // Initialize wake lock for background operation
        val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = powerManager.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "BadUSB::ScriptExecutionWakeLock"
        )
        // Make wake lock non-reference counted so it stays active even when screen locks
        wakeLock?.setReferenceCounted(false)
        
        initViews()
        setupListeners()
    }
    
    private fun initViews() {
        btnLoadScript = findViewById(R.id.btnLoadScript)
        btnRunScript = findViewById(R.id.btnRunScript)
        btnStopScript = findViewById(R.id.btnStopScript)
        tvScriptInfo = findViewById(R.id.tvScriptInfo)
        tvScriptContent = findViewById(R.id.tvScriptContent)
        tvStatus = findViewById(R.id.tvStatus)
        progressBar = findViewById(R.id.progressBar)
        tvProgress = findViewById(R.id.tvProgress)
        cardProgress = findViewById(R.id.cardProgress)
    }
    
    private fun setupListeners() {
        btnLoadScript.setOnClickListener {
            loadScript()
        }
        
        btnRunScript.setOnClickListener {
            runScript()
        }
        
        btnStopScript.setOnClickListener {
            stopScript()
        }
    }
    
    @Suppress("DEPRECATION")
    private fun loadScript() {
        val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
            type = "*/*"
            addCategory(Intent.CATEGORY_OPENABLE)
        }
        startActivityForResult(Intent.createChooser(intent, "Select script file"), REQUEST_CODE_PICK_FILE)
    }
    
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        
        if (requestCode == REQUEST_CODE_PICK_FILE && resultCode == RESULT_OK) {
            data?.data?.let { uri ->
                loadScriptFromUri(uri)
            }
        }
    }
    
    private fun loadScriptFromUri(uri: Uri) {
        try {
            contentResolver.openInputStream(uri)?.use { inputStream ->
                val reader = BufferedReader(InputStreamReader(inputStream))
                val script = reader.readText()
                
                currentScript = script
                scriptCommands = parser.parse(script)
                
                tvScriptContent.text = script
                @Suppress("SetTextI18n")
                tvScriptInfo.text = "Script loaded: ${scriptCommands.size} commands"
                btnRunScript.isEnabled = true
                
                updateStatus("Script loaded successfully")
                runOnUiThread {
                    Toast.makeText(this@MainActivity, "Script loaded: ${scriptCommands.size} commands", Toast.LENGTH_SHORT).show()
                }
            }
        } catch (e: Exception) {
            updateStatus("Error loading script: ${e.message}")
            runOnUiThread {
                Toast.makeText(this@MainActivity, "Error: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }
    
    private fun runScript() {
        if (scriptCommands.isEmpty()) {
            Toast.makeText(this, "No script loaded", Toast.LENGTH_SHORT).show()
            return
        }
        
        if (isRunning) {
            Toast.makeText(this, "Script is already running", Toast.LENGTH_SHORT).show()
            return
        }
        
        // Enter ready mode
        btnRunScript.isEnabled = false
        btnLoadScript.isEnabled = false
        btnStopScript.isEnabled = true
        
        // Show progress card
        cardProgress.visibility = View.VISIBLE
        progressBar.progress = 0
        updateProgress(0, scriptCommands.size)
        
        // CRITICAL: Acquire wake lock IMMEDIATELY when run button is tapped
        // This ensures app continues even if screen locks right after tapping
        wakeLock?.acquire(10*60*1000L) // 10 minute timeout
        Log.d("BadUSB", "Wake lock acquired IMMEDIATELY - app will work even if screen locks")
        
        // Turn off screen for stealth mode (script continues in background)
        turnOffScreenForStealth()
        
        updateStatus("⏳ READY MODE: Waiting for PC connection...")
        Toast.makeText(this, "Ready! Connect to PC now...", Toast.LENGTH_LONG).show()
        
        // Use executionScope instead of lifecycleScope - continues even when screen locks
        executionScope.launch {
            try {
                // Wait for USB connection
                updateStatus("⏳ READY MODE: Plug phone into target PC...")
                
                var deviceFound = false
                var attempts = 0
                val maxAttempts = 60 // 1 minute max wait
                
                // Poll for USB connection with better feedback
                while (!deviceFound && attempts < maxAttempts && !isRunning) {
                    val initResult = withTimeoutOrNull(2000) {
                        withContext(Dispatchers.IO) {
                            keyInjector.initialize()
                        }
                    }
                    deviceFound = initResult == true
                    
                    if (!deviceFound) {
                        attempts++
                        delay(1000) // Check every second
                        if (attempts % 5 == 0) {
                            // Every 5 seconds, remind user to connect to PC
                            updateStatus("⏳ READY MODE: Connect USB cable to PC... (${attempts}s)")
                        } else {
                            updateStatus("⏳ READY MODE: Waiting for PC connection... (${attempts}s)")
                        }
                    } else {
                        Log.d("BadUSB", "✓ Device found and verified connected to PC!")
                    }
                }
                
                if (!deviceFound) {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(this@MainActivity, "❌ Timeout: No PC connected", Toast.LENGTH_LONG).show()
                        updateStatus("❌ Ready mode timeout - no connection")
                        cardProgress.visibility = View.GONE
                    }
                    btnRunScript.isEnabled = true
                    btnLoadScript.isEnabled = true
                    btnStopScript.isEnabled = false
                    return@launch
                }
                
                // PC CONNECTED! Start countdown
                updateStatus("✅ PC CONNECTED! Starting in...")
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@MainActivity, "✅ PC Connected! Starting...", Toast.LENGTH_SHORT).show()
                }
                
                for (countdown in 5 downTo 1) {
                    updateStatus("✅ PC CONNECTED! Starting in $countdown...")
                    delay(1000)
                }
                
                // START EXECUTION
                isRunning = true
                updateStatus("🚀 EXECUTING SCRIPT...")
                
                // Execute commands with timeout protection
                withTimeoutOrNull(300000) { // 5 minute timeout
                    executeCommands(scriptCommands)
                }
                
                if (isRunning) {
                    updateStatus("✅ Script completed successfully!")
                    withContext(Dispatchers.Main) {
                        Toast.makeText(this@MainActivity, "✅ Script completed!", Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (e: Exception) {
                updateStatus("❌ Error: ${e.message}")
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@MainActivity, "❌ Error: ${e.message}", Toast.LENGTH_LONG).show()
                }
                Log.e("BadUSB", "Script execution error", e)
            } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
                updateStatus("❌ Script timeout (5 minutes)")
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@MainActivity, "❌ Script timed out", Toast.LENGTH_LONG).show()
                }
            } finally {
                // Turn screen back on when script completes
                withContext(Dispatchers.Main) {
                    turnOnScreen()
                }
                
                // CRITICAL: Always release all keys when script finishes
                try {
                    keyInjector.releaseAllKeys()
                    delay(100)
                    Log.d("BadUSB", "Released all keys after script execution")
                } catch (e: Exception) {
                    Log.e("BadUSB", "Error releasing keys: ${e.message}")
                }
                
                // Release wake lock
                if (wakeLock?.isHeld == true) {
                    wakeLock?.release()
                    Log.d("BadUSB", "Wake lock released")
                }
                
                withContext(Dispatchers.Main) {
                    isRunning = false
                    btnRunScript.isEnabled = true
                    btnStopScript.isEnabled = false
                    btnLoadScript.isEnabled = true
                    cardProgress.visibility = View.GONE
                }
            }
        }
    }
    
    private fun updateProgress(current: Int, total: Int) {
        val progress = if (total > 0) (current * 100) / total else 0
        progressBar.progress = progress
        tvProgress.text = "$current / $total commands (${progress}%)"
    }
    
    private suspend fun executeCommands(commands: List<ScriptCommand>) {
        var commandIndex = 0
        var errorCount = 0
        val maxErrors = 999 // Allow many errors - keep trying (was 3)
        var lastUpdateTime = 0L
        
        var i = 0
        while (i < commands.size) {
            if (!isRunning) {
                updateStatus("⏹ Script stopped by user")
                break
            }
            
            val command = commands[i]
            try {
                commandIndex++
                
                // Update progress on UI thread (but throttle updates to max 10 per second)
                val currentTime = System.currentTimeMillis()
                if (currentTime - lastUpdateTime > 100 || commandIndex == 1 || commandIndex == commands.size) {
                    withContext(Dispatchers.Main) {
                        updateProgress(commandIndex, commands.size)
                        updateStatus("⚡ Command $commandIndex/${commands.size}: ${getCommandDescription(command)}")
                    }
                    lastUpdateTime = currentTime
                }
                
                // Yield to keep UI responsive
                kotlinx.coroutines.yield()
                
                // Check for Windows+R combination: GUI followed by DELAY then STRING with single character
                if (command.type == CommandType.GUI) {
                    // Look ahead for DELAY then STRING with single char
                    var nextIndex = i + 1
                    // Skip DELAY if present
                    if (nextIndex < commands.size && commands[nextIndex].type == CommandType.DELAY) {
                        nextIndex++
                    }
                    // Check if next is STRING with single character (trim so " r" counts as "r")
                    if (nextIndex < commands.size && 
                        commands[nextIndex].type == CommandType.STRING &&
                        commands[nextIndex].value.trim().length == 1) {
                        val key = commands[nextIndex].value.trim()[0]
                        Log.d("BadUSB", "Detected Windows+$key combination - sending as single HID report")
                        // Send Windows+key combination on IO dispatcher
                        val success = withTimeoutOrNull(10000) {
                            withContext(Dispatchers.IO) {
                                keyInjector.injectGUIWithKey(key)
                                true
                            }
                        }
                        if (success == null) {
                            errorCount++
                            Log.w("BadUSB", "Command $commandIndex (Windows+$key) timed out")
                            updateStatus("⚠ Command $commandIndex timed out, continuing...")
                            if (errorCount >= maxErrors) {
                                throw Exception("Too many timeouts ($maxErrors). Script may not be working correctly.")
                            }
                        } else {
                            errorCount = 0
                        }
                        // Skip the DELAY and STRING commands since we handled them
                        i = nextIndex + 1
                        continue
                    } else {
                        Log.d("BadUSB", "GUI command not followed by single-char STRING - sending Windows key only")
                    }
                }
                
                // Add timeout per command to prevent hanging
                // Use longer timeout for commands with new delays
                val timeoutMs = when (command.type) {
                    CommandType.DELAY -> command.delay + 1000L // Delay time + 1 second buffer
                    CommandType.STRING -> (command.value.length * 15L) + 5000L // 15ms per char (10ms + overhead) + 5s buffer
                    CommandType.ENTER -> 5000L // 5 seconds for ENTER (now sent twice with delays)
                    else -> 3000L // 3 seconds for single key presses
                }.coerceAtMost(30000L) // Max 30 seconds (increased from 15s)
                
                // Yield before executing command to keep UI responsive
                kotlinx.coroutines.yield()
                
                val success = withTimeoutOrNull(timeoutMs) {
                    // Run all key injection on IO dispatcher to prevent UI blocking
                    withContext(Dispatchers.IO) {
                        when (command.type) {
                            CommandType.DELAY -> {
                                keyInjector.injectDelay(command.delay)
                                true
                            }
                            CommandType.STRING -> {
                                keyInjector.injectString(command.value)
                                // Add delay after long commands to ensure all characters are typed before ENTER
                                if (command.value.length > 50) {
                                    delay(300) // 300ms delay after long commands to ensure completion
                                } else if (command.value.contains("powershell", ignoreCase = true) && command.value.length < 50) {
                                    delay(500) // 0.5 second for PowerShell startup commands only
                                }
                                true
                            }
                            CommandType.ENTER -> {
                                keyInjector.injectEnter()
                                // Minimal delay - Flipper Zero doesn't wait long
                                // Only add delay after Enter on very long commands
                                if (i > 0 && commands[i-1].type == CommandType.STRING && commands[i-1].value.length > 500) {
                                    delay(1000) // 1 second - reduced from 2s to match Flipper Zero speed
                                }
                                true
                            }
                            CommandType.GUI -> {
                                if (command.value.isNotEmpty() && command.value.length == 1) {
                                    keyInjector.injectGUIWithKey(command.value[0])
                                } else {
                                    keyInjector.injectGUI()
                                }
                                true
                            }
                            else -> {
                                // Skip unknown commands
                                true
                            }
                        }
                    }
                }
                
                if (success == null) {
                    // Command timed out
                    errorCount++
                    Log.w("BadUSB", "Command $commandIndex timed out")
                    updateStatus("⚠ Command $commandIndex timed out, continuing...")
                    
                    if (errorCount >= maxErrors) {
                        throw Exception("Too many timeouts ($maxErrors). Script may not be working correctly.")
                    }
                } else {
                    // Reset error count on success
                    errorCount = 0
                }
                
                i++
            } catch (e: Exception) {
                errorCount++
                Log.e("BadUSB", "Error executing command $commandIndex: ${e.message}", e)
                updateStatus("❌ Error at command $commandIndex: ${e.message}")
                
                // If too many errors, stop execution
                if (errorCount >= maxErrors) {
                    throw Exception("Too many errors ($errorCount). Stopping script execution.")
                }
                
                // Otherwise, continue with next command
                Log.w("BadUSB", "Continuing despite error...")
                i++
            }
        }
        
        // Show final status
        withContext(Dispatchers.Main) {
            if (errorCount > 0 && errorCount < maxErrors) {
                updateStatus("⚠ Script completed with $errorCount warnings")
                Toast.makeText(this@MainActivity, "⚠ Completed with warnings", Toast.LENGTH_SHORT).show()
            } else if (errorCount == 0) {
                updateStatus("✅ All $commandIndex commands executed successfully!")
            }
            updateProgress(commands.size, commands.size)
        }
    }
    
    private fun stopScript() {
        isRunning = false
        updateStatus("⏹ Stopping script and releasing keys...")
        
        // Release wake lock
        if (wakeLock?.isHeld == true) {
            wakeLock?.release()
            Log.d("BadUSB", "Wake lock released (stopped by user)")
        }
        
        // CRITICAL: Release all keys IMMEDIATELY to prevent stuck keys on Windows
        lifecycleScope.launch {
            try {
                // Release keys immediately and aggressively
                keyInjector.releaseAllKeys()
                // Send additional release reports to be sure
                delay(50)
                keyInjector.releaseAllKeys()
                withContext(Dispatchers.Main) {
                    updateStatus("⏹ Script stopped - all keys released")
                    Toast.makeText(this@MainActivity, "Script stopped", Toast.LENGTH_SHORT).show()
                    cardProgress.visibility = View.GONE
                }
                Log.d("BadUSB", "Released all keys after stop (sent twice)")
            } catch (e: Exception) {
                Log.e("BadUSB", "Error releasing keys: ${e.message}")
                updateStatus("⏹ Script stopped")
            }
        }
        
        btnRunScript.isEnabled = true
        btnStopScript.isEnabled = false
        btnLoadScript.isEnabled = true
    }
    
    override fun onPause() {
        super.onPause()
        // DO NOT release keys when script is running - it corrupts USB HID state!
        // Wake lock keeps the script running in background, so we must not interfere
        if (!isRunning) {
            // Only release keys if script is NOT running (user manually paused)
            lifecycleScope.launch {
                try {
                    keyInjector.releaseAllKeys()
                } catch (e: Exception) {
                    Log.e("BadUSB", "Error releasing keys on pause: ${e.message}")
                }
            }
        } else {
            Log.d("BadUSB", "Screen locked but script is running - keeping USB HID active")
        }
    }
    
    override fun onDestroy() {
        super.onDestroy()
        
        // Cancel execution scope to prevent leaks
        executionScope.cancel()
        
        // Release wake lock if still held
        if (wakeLock?.isHeld == true) {
            wakeLock?.release()
            Log.d("BadUSB", "Wake lock released on destroy")
        }
        
        // CRITICAL: Always release all keys when app is destroyed
        lifecycleScope.launch {
            try {
                keyInjector.releaseAllKeys()
                delay(100) // Give time for release reports to be sent
                keyInjector.cleanup()
                Log.d("BadUSB", "Released all keys and cleaned up on destroy")
            } catch (e: Exception) {
                Log.e("BadUSB", "Error releasing keys on destroy: ${e.message}")
            }
        }
    }
    
    private fun updateStatus(message: String) {
        runOnUiThread {
            tvStatus.text = message
        }
    }
    
    private fun getCommandDescription(command: ScriptCommand): String {
        return when (command.type) {
            CommandType.DELAY -> "Wait ${command.delay}ms"
            CommandType.STRING -> {
                val preview = if (command.value.length > 30) {
                    "${command.value.take(30)}..."
                } else {
                    command.value
                }
                "Type: $preview"
            }
            CommandType.ENTER -> "Press Enter"
            CommandType.GUI -> "Press Windows Key"
            CommandType.REM -> "Comment"
            else -> command.type.name
        }
    }
    
    override fun onResume() {
        super.onResume()
        // Show log file path when app resumes (after disconnecting from HID mode)
        val logPath = keyInjector.getLogFilePath()
        if (logPath != null) {
            Log.d("BadUSB", "Log file available at: $logPath")
            Log.d("BadUSB", "View logs with: adb pull $logPath")
        }
    }
    
    /**
     * Turns off the screen for stealth mode while keeping CPU running via wake lock
     * Tries multiple methods with graceful fallbacks
     */
    private fun turnOffScreenForStealth() {
        try {
            // Method 1: Use root command to turn off screen (most reliable)
            try {
                val process = Runtime.getRuntime().exec(arrayOf("su", "-c", "input keyevent KEYCODE_POWER"))
                val exitCode = process.waitFor()
                if (exitCode == 0) {
                    Log.d("BadUSB", "✓ Screen turned off via root command (KEYCODE_POWER)")
                    // Also remove keep-screen-on flag
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    return
                } else {
                    Log.d("BadUSB", "Root command failed with exit code $exitCode, trying alternative...")
                }
            } catch (e: Exception) {
                Log.w("BadUSB", "Root command failed: ${e.message}, trying alternative...")
            }
            
            // Method 2: Try goToSleep() via reflection (requires system permission)
            try {
                val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
                val method = powerManager.javaClass.getMethod("goToSleep", Long::class.javaPrimitiveType)
                method.invoke(powerManager, SystemClock.uptimeMillis())
                Log.d("BadUSB", "✓ Screen turned off completely via goToSleep()")
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                return
            } catch (e: NoSuchMethodException) {
                Log.d("BadUSB", "goToSleep() method not available, trying alternative...")
            } catch (e: SecurityException) {
                Log.d("BadUSB", "goToSleep() requires system permission, trying alternative...")
            } catch (e: Exception) {
                Log.w("BadUSB", "goToSleep() failed: ${e.message}")
            }
            
            // Method 3: Remove keep-screen-on flag (screen will timeout and turn off completely)
            try {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                Log.d("BadUSB", "✓ Removed keep-screen-on flag (screen will timeout and turn off completely)")
            } catch (e: Exception) {
                Log.w("BadUSB", "Could not remove keep-screen-on flag: ${e.message}")
            }
            
        } catch (e: Exception) {
            Log.e("BadUSB", "Error turning off screen: ${e.message}")
            // Don't fail the script if screen control fails
        }
    }
    
    /**
     * Turns screen back on after script execution
     */
    private fun turnOnScreen() {
        try {
            // Method 1: Use root command to wake screen (most reliable)
            try {
                val process = Runtime.getRuntime().exec(arrayOf("su", "-c", "input keyevent KEYCODE_WAKEUP"))
                val exitCode = process.waitFor()
                if (exitCode == 0) {
                    Log.d("BadUSB", "✓ Screen woken up via root command (KEYCODE_WAKEUP)")
                } else {
                    Log.d("BadUSB", "Root wake command failed with exit code $exitCode, trying alternative...")
                }
            } catch (e: Exception) {
                Log.w("BadUSB", "Root wake command failed: ${e.message}, trying alternative...")
            }
            
            // Method 2: Wake up device using wake lock
            try {
                val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
                val screenWakeLock = powerManager.newWakeLock(
                    PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
                    "BadUSB::WakeScreen"
                )
                screenWakeLock.acquire(100) // Hold for 100ms to wake screen
                screenWakeLock.release()
                Log.d("BadUSB", "✓ Screen woken up via wake lock")
            } catch (e: Exception) {
                Log.w("BadUSB", "Wake lock method failed: ${e.message}")
            }
            
            // Method 3: Re-enable keep screen on flag
            try {
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                Log.d("BadUSB", "✓ Keep-screen-on flag restored")
            } catch (e: Exception) {
                Log.w("BadUSB", "Could not restore keep-screen-on flag: ${e.message}")
            }
            
        } catch (e: Exception) {
            Log.e("BadUSB", "Error turning on screen: ${e.message}")
        }
    }
}
