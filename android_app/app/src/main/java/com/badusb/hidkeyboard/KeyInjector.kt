package com.badusb.hidkeyboard

import android.content.Context
import android.util.Log
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import java.io.DataOutputStream
import java.io.IOException
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.File
import java.io.FileOutputStream
import java.io.FileWriter
import java.util.concurrent.TimeUnit
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class KeyInjector(private val context: Context) {
    private val TAG = "KeyInjector"
    private var usbHidDevice: String? = null
    private var hidg0Device: File? = null  // /dev/hidg0 created by USB Gadget Tool
    private var hidg0OutputStream: FileOutputStream? = null  // Keep file open like Flipper Zero does
    // ADB mode removed - it types on phone screen, not PC!
    // private var useAdbMode: Boolean = false
    private var logFile: File? = null
    private var logWriter: FileWriter? = null
    
    init {
        // Create log file in app's external files directory (accessible via ADB after disconnecting)
        try {
            val externalDir = context.getExternalFilesDir(null)
            if (externalDir != null) {
                val logDir = File(externalDir, "logs")
                logDir.mkdirs()
                val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                logFile = File(logDir, "badusb_$timestamp.log")
                logWriter = FileWriter(logFile, true)
                logToFile("=== BadUSB Session Started ===")
            } else {
                Log.e(TAG, "External files directory is null - cannot create log file")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to create log file: ${e.message}")
        }
    }
    
    private fun logToFile(message: String) {
        try {
            val timestamp = SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date())
            logWriter?.write("[$timestamp] $message\n")
            logWriter?.flush()
        } catch (e: Exception) {
            // Ignore - logging shouldn't break the app
        }
    }
    
    // Root-based USB HID key injection (like Flipper Zero BadUSB)
    // Requires: Root access, USB OTG enabled, phone connected to PC via USB
    // Fallback: ADB mode (requires ADB server running on connected computer)
    
    fun initialize(): Boolean {
        // Find USB HID device when initialized
        // This should be called from a coroutine context to avoid blocking
        
        // CRITICAL: Test root access FIRST - this will trigger permission prompt
        logToFile("=== Initializing KeyInjector ===")
        logToFile("Testing root access...")
        Log.e(TAG, "🔴 TESTING ROOT ACCESS - You should see a root permission prompt!")
        
        // Check SELinux status (LineageOS might have restrictions)
        var selinuxStatus = "unknown"
        try {
            val selinuxProcess = Runtime.getRuntime().exec("getenforce")
            val selinuxReader = BufferedReader(InputStreamReader(selinuxProcess.inputStream))
            selinuxStatus = selinuxReader.readLine()?.trim() ?: "unknown"
            selinuxReader.close()
            selinuxProcess.waitFor()
            logToFile("SELinux status: $selinuxStatus")
            Log.e(TAG, "SELinux status: $selinuxStatus")
            
            if (selinuxStatus == "Enforcing") {
                logToFile("⚠ SELinux is Enforcing - attempting to set to Permissive")
                Log.w(TAG, "⚠ SELinux is Enforcing - attempting to set to Permissive")
                
                // Try to set SELinux to Permissive (requires root)
                val setPermissive = executeRootCommand("setenforce 0")
                if (setPermissive) {
                    logToFile("✓ Successfully set SELinux to Permissive")
                    Log.e(TAG, "✓ Successfully set SELinux to Permissive")
                    
                    // Verify it changed
                    Thread.sleep(500)
                    val verifyProcess = Runtime.getRuntime().exec("getenforce")
                    val verifyReader = BufferedReader(InputStreamReader(verifyProcess.inputStream))
                    val newStatus = verifyReader.readLine()?.trim() ?: "unknown"
                    verifyReader.close()
                    verifyProcess.waitFor()
                    logToFile("SELinux status after change: $newStatus")
                    Log.d(TAG, "SELinux status after change: $newStatus")
                } else {
                    logToFile("❌ Failed to set SELinux to Permissive - root may not have permission")
                    Log.e(TAG, "❌ Failed to set SELinux to Permissive")
                    logToFile("You may need to set it manually: su -c 'setenforce 0'")
                }
            } else if (selinuxStatus == "Permissive") {
                logToFile("✓ SELinux is already Permissive")
                Log.d(TAG, "✓ SELinux is already Permissive")
            }
        } catch (e: Exception) {
            logToFile("Could not check SELinux: ${e.message}")
        }
        
        // Check if su binary exists
        try {
            val suCheck = Runtime.getRuntime().exec("which su")
            val suReader = BufferedReader(InputStreamReader(suCheck.inputStream))
            val suPath = suReader.readLine()?.trim()
            suReader.close()
            suCheck.waitFor()
            if (suPath.isNullOrEmpty()) {
                val errorMsg = "❌ NO SU BINARY FOUND - Phone may not be rooted!"
                Log.e(TAG, errorMsg)
                logToFile(errorMsg)
                return false
            } else {
                logToFile("Found su binary at: $suPath")
                Log.d(TAG, "Found su binary at: $suPath")
            }
        } catch (e: Exception) {
            logToFile("Could not find su binary: ${e.message}")
        }
        
        val rootTest = executeRootCommand("id")
        if (!rootTest) {
            val errorMsg = "❌ ROOT ACCESS FAILED - App cannot get root permission!"
            Log.e(TAG, errorMsg)
            logToFile(errorMsg)
            logToFile("LineageOS 22.2 may have restrictions:")
            logToFile("  1. Check Developer Options → Root access")
            logToFile("  2. Check Magisk/SuperSU settings")
            logToFile("  3. Try: Settings → Developer Options → Root access → Apps and ADB")
            logToFile("  4. Grant root permission when prompted")
            logToFile("  5. Check 'Remember' in SuperSU/Magisk")
            return false
        }
        
        val rootMsg = "✓ Root access confirmed!"
        Log.e(TAG, rootMsg)
        logToFile(rootMsg)
        
        // Verify we actually got root (uid should be 0)
        val idCheck = executeRootCommand("id | grep 'uid=0'")
        if (idCheck) {
            logToFile("✓ Verified root (uid=0)")
        } else {
            logToFile("⚠ Root test passed but uid is not 0")
        }
        
        return try {
            // PRIORITY 1: Check for /dev/hidg* devices (created by USB Gadget Tool)
            // Search for hidg0, hidg1, etc.
            var hidgDevice: File? = null
            for (i in 0..9) {
                val hidg = File("/dev/hidg$i")
                if (hidg.exists()) {
                    hidgDevice = hidg
                    logToFile("Found /dev/hidg$i")
                    break
                }
            }
            
            // If no hidg device found, check existing USB gadgets for HID function
            if (hidgDevice == null) {
                logToFile("No /dev/hidg* found, checking existing USB gadgets...")
                try {
                    // Check for existing gadgets (USB Gadget Tool might have created them)
                    val gadgetCheck = Runtime.getRuntime().exec(arrayOf("su", "-c", "ls /sys/kernel/config/usb_gadget/ 2>/dev/null"))
                    val gadgetReader = BufferedReader(InputStreamReader(gadgetCheck.inputStream))
                    val gadgets = gadgetReader.readLines().filter { it.isNotBlank() }
                    gadgetReader.close()
                    gadgetCheck.waitFor()
                    
                    logToFile("Found USB gadgets: ${gadgets.joinToString()}")
                    
                    // Check each gadget for HID function
                    for (gadget in gadgets) {
                        val hidFunctionPath = "/sys/kernel/config/usb_gadget/$gadget/functions/hid.usb0"
                        val hidFunctionExists = executeRootCommand("test -d $hidFunctionPath")
                        
                        if (hidFunctionExists) {
                            logToFile("Found HID function in gadget: $gadget")
                            
                            // Check if device file exists (contains major:minor)
                            val devFile = "$hidFunctionPath/dev"
                            val devContent = try {
                                val devProcess = Runtime.getRuntime().exec(arrayOf("su", "-c", "cat $devFile 2>/dev/null"))
                                val devReader = BufferedReader(InputStreamReader(devProcess.inputStream))
                                val content = devReader.readLine()?.trim()
                                devReader.close()
                                devProcess.waitFor()
                                content
                            } catch (e: Exception) {
                                null
                            }
                            
                            if (!devContent.isNullOrEmpty()) {
                                logToFile("HID function dev file content: $devContent")
                                // Device might be created when gadget is bound
                                // Try to find it by major:minor number
                                val parts = devContent.split(":")
                                if (parts.size == 2) {
                                    val major = parts[0].toIntOrNull()
                                    val minor = parts[1].toIntOrNull()
                                    if (major != null && minor != null) {
                                        // Try to find device with this major:minor
                                        val findDev = Runtime.getRuntime().exec(arrayOf("su", "-c", "find /dev -type c -exec ls -l {} \\; | grep \"$major.*$minor\" | head -1 | awk '{print \\\$NF}'"))
                                        val findReader = BufferedReader(InputStreamReader(findDev.inputStream))
                                        val devicePath = findReader.readLine()?.trim()
                                        findReader.close()
                                        findDev.waitFor()
                                        
                                        if (!devicePath.isNullOrEmpty() && File(devicePath).exists()) {
                                            logToFile("Found HID device via major:minor: $devicePath")
                                            hidgDevice = File(devicePath)
                                            break
                                        }
                                    }
                                }
                            }
                            
                            // Also check if /dev/hidg0 exists now (might be created dynamically)
                            val hidg0Check = File("/dev/hidg0")
                            if (hidg0Check.exists()) {
                                logToFile("Found /dev/hidg0 after checking gadgets")
                                hidgDevice = hidg0Check
                                break
                            }
                        }
                    }
                } catch (e: Exception) {
                    logToFile("Error checking USB gadgets: ${e.message}")
                }
            }
            
            // PRIORITY 1: Use found HID gadget device
            if (hidgDevice != null && hidgDevice.exists()) {
                logToFile("Found ${hidgDevice.absolutePath} - checking permissions...")
                
                // Try to open directly first (USB Gadget Tool might set permissions)
                var canWriteDirectly = false
                try {
                    val testStream = FileOutputStream(hidgDevice)
                    testStream.close()
                    canWriteDirectly = true
                    logToFile("✓ Can write to ${hidgDevice.absolutePath} directly (no root needed)")
                } catch (e: Exception) {
                    logToFile("✗ Cannot write directly: ${e.message}")
                    // Try to fix permissions with root
                    logToFile("Attempting to fix permissions with root...")
                    val chmodSuccess = executeRootCommand("chmod 666 ${hidgDevice.absolutePath}")
                    if (chmodSuccess) {
                        logToFile("✓ Fixed permissions with root")
                        Thread.sleep(500)
                        // Try again
                        try {
                            val testStream2 = FileOutputStream(hidgDevice)
                            testStream2.close()
                            canWriteDirectly = true
                            logToFile("✓ Can now write after chmod")
                        } catch (e2: Exception) {
                            logToFile("✗ Still cannot write after chmod: ${e2.message}")
                        }
                } else {
                    logToFile("✗ Failed to chmod ${hidgDevice.absolutePath} - root permission denied?")
                    }
                    
                    // Try using root shell to write directly (bypasses SELinux restrictions)
                    if (!canWriteDirectly) {
                        logToFile("Trying root shell method to write to ${hidgDevice.absolutePath}...")
                        // Use printf to write binary data directly via root shell
                        val testWrite = executeRootCommand("printf '\\x00\\x00\\x00\\x00\\x00\\x00\\x00\\x00' > ${hidgDevice.absolutePath} 2>/dev/null")
                        if (testWrite) {
                            logToFile("✓ Can write via root shell method")
                            // We'll use root method for all writes - don't try to open FileOutputStream
                            // Instead, we'll write via root commands
                            hidg0Device = hidgDevice
                            logToFile("⚠ Using root shell method for all writes (SELinux may block direct access)")
                            return true  // Device found, but we'll use root method
                        }
                    }
                }
                
                if (canWriteDirectly) {
                    hidg0Device = hidgDevice
                    // Keep file open continuously like Flipper Zero does (Windows needs this)
                    try {
                        hidg0OutputStream = FileOutputStream(hidgDevice)
                        val msg1 = "🔵🔵🔵 FOUND ${hidgDevice.absolutePath} - USB Gadget Tool enabled! 🔵🔵🔵"
                        Log.e(TAG, msg1)
                        logToFile(msg1)
                        val msg2 = "🔵 Opened ${hidgDevice.absolutePath} and keeping it open (like Flipper Zero)"
                        Log.e(TAG, msg2)
                        logToFile(msg2)
                        val msg3 = "🔵 Will use direct HID report writing to send keystrokes to PC"
                        Log.e(TAG, msg3)
                        logToFile(msg3)
                        val msg4 = "🔵 This will send keystrokes to connected PC, NOT phone screen"
                        Log.e(TAG, msg4)
                        logToFile(msg4)
                        
                        // Initialize device with null report (Windows sometimes needs this)
                        // Send multiple null reports to "wake up" Windows
                        try {
                            val initReport = byteArrayOf(0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00)
                            repeat(3) {
                                hidg0OutputStream!!.write(initReport)
                                hidg0OutputStream!!.flush()
                                Thread.sleep(50) // Small delay between init reports
                            }
                            val initMsg = "✓ Sent 3 initialization reports to ${hidgDevice.absolutePath}"
                            Log.d(TAG, initMsg)
                            logToFile(initMsg)
                        } catch (e: Exception) {
                            val errorMsg = "Could not send init report: ${e.message}"
                            Log.w(TAG, errorMsg)
                            logToFile(errorMsg)
                        }
                        
                        return true
                    } catch (e: Exception) {
                        Log.w(TAG, "Could not open ${hidgDevice.absolutePath} for continuous access: ${e.message}")
                        // Fall back to opening/closing per write
                        hidg0Device = hidgDevice
                        return true
                    }
                } else {
                    Log.w(TAG, "${hidgDevice.absolutePath} exists but not writable - trying to fix permissions...")
                    // Try to fix permissions
                    executeRootCommand("chmod 666 ${hidgDevice.absolutePath}")
                    Thread.sleep(500)
                    if (hidgDevice.canWrite() || File(hidgDevice.absolutePath).canWrite()) {
                        hidg0Device = hidgDevice
                        Log.d(TAG, "✓ Fixed permissions, ${hidgDevice.absolutePath} is now writable")
                        return true
                    } else {
                        Log.e(TAG, "❌ ${hidgDevice.absolutePath} exists but cannot write to it (permission denied)")
                    }
                }
            } else {
                Log.w(TAG, "⚠ No HID gadget device found (/dev/hidg* or USB gadget HID function)")
                Log.w(TAG, "⚠ Make sure:")
                Log.w(TAG, "   1. USB Gadget Tool app is installed")
                Log.w(TAG, "   2. HID Keyboard is enabled/activated in USB Gadget Tool")
                Log.w(TAG, "   3. Phone is connected to PC via USB")
            }
            
            // PRIORITY 2: Try to find /dev/input/eventX device
            usbHidDevice = findUsbHidDevice()
            if (usbHidDevice == null && hidg0Device == null) {
                // CRITICAL: No USB HID gadget found - DO NOT use phone-internal devices
                Log.e(TAG, "❌❌❌ NO USB HID GADGET DEVICE FOUND!")
                Log.e(TAG, "❌ Will NOT execute on phone - keystrokes must go to PC!")
                Log.e(TAG, "❌ Solutions:")
                Log.e(TAG, "   1. Enable HID Keyboard in USB Gadget Tool")
                Log.e(TAG, "   2. Connect phone to PC via USB")
                Log.e(TAG, "   3. Check if /dev/hidg* device exists when connected")
                logToFile("❌❌❌ INITIALIZATION FAILED - No USB HID Gadget found")
                logToFile("❌ App will NOT execute keystrokes on phone")
                return false  // FAIL - don't proceed without USB HID gadget
            }
            
            // Success - we have either hidg0Device or usbHidDevice
            // CRITICAL: Verify it's actually connected to a PC before proceeding
            if (hidg0Device != null) {
                // Verify USB gadget is actually bound to a host (PC)
                val isConnected = verifyUsbGadgetConnected()
                if (!isConnected) {
                    Log.w(TAG, "⚠ USB gadget device found but NOT connected to PC")
                    logToFile("⚠ USB gadget device found but NOT connected to PC")
                    logToFile("⚠ Please connect the other end of the cable to the PC")
                    // Return false - don't proceed if not connected to PC
                    return false
                }
                Log.d(TAG, "✓ Verified USB gadget is connected to PC")
                logToFile("✓ Verified USB gadget is connected to PC")
                Log.e(TAG, "✓✓✓ Using USB HID Gadget device: ${hidg0Device!!.absolutePath}")
                logToFile("✓✓✓ Using USB HID Gadget device: ${hidg0Device!!.absolutePath}")
            } else if (usbHidDevice != null) {
                Log.e(TAG, "✓✓✓ Using USB HID device: $usbHidDevice")
                logToFile("✓✓✓ Using USB HID device: $usbHidDevice")
            }
            
            true  // Success - we have a USB HID gadget device and it's connected
        } catch (e: Exception) {
            Log.e(TAG, "Error during initialization: ${e.message}", e)
            false
        }
    }
    
    /**
     * Lightweight check if USB device is available (without full initialization)
     * Used for background monitoring
     */
    fun isDeviceAvailable(): Boolean {
        return try {
            // Quick check if device file exists
            val device = hidg0Device
            if (device != null && device.exists()) {
                return true
            }
            
            // Check if /dev/hidg0 exists
            for (i in 0..9) {
                val hidg = File("/dev/hidg$i")
                if (hidg.exists()) {
                    return true
                }
            }
            false
        } catch (e: Exception) {
            false
        }
    }
    
    // checkAdbMode() function removed - ADB mode types on phone, not PC!
    // All keystrokes must go through USB HID gadget device only
    
    suspend fun injectDelay(milliseconds: Int) {
        Log.d(TAG, "Delay: ${milliseconds}ms")
        delay(milliseconds.toLong())
    }
    
    suspend fun injectString(text: String) {
        Log.d(TAG, "Typing to PC: ${text.take(50)}... (${text.length} characters)")
        logToFile("Typing string: ${text.take(100)}... (${text.length} chars)")
        
        // ADB mode removed - it types on phone, not PC!
        // All keystrokes must go through USB HID gadget device
        
        // PRIORITY 1: Use /dev/hidg0 if available (created by USB Gadget Tool)
        if (hidg0Device != null && hidg0Device!!.exists()) {
            Log.d(TAG, "Using /dev/hidg0 for keystroke injection to PC (Flipper Zero speed)")
            for ((index, char) in text.withIndex()) {
                // Yield every 100 characters to prevent UI blocking (less frequent for speed)
                // Flipper Zero doesn't yield, but we need to keep UI responsive
                if (index > 0 && index % 100 == 0) {
                    kotlinx.coroutines.yield()
                }
                try {
                    // Reduced timeout - Flipper Zero is fast, so we should be too
                    withTimeoutOrNull(200) { // 200ms timeout per character (reduced from 500ms)
                        sendCharToHidg0(char)
                    } ?: run {
                        Log.w(TAG, "Character '$char' at position $index timed out, skipping")
                        logToFile("Character '$char' at position $index timed out")
                    }
                    // Small delay for Android USB stack reliability
                    // Flipper Zero has dedicated hardware, Android needs delay
                    delay(10) // 10ms per character ensures buffer doesn't overflow
                } catch (e: Exception) {
                    Log.e(TAG, "Error injecting character '$char' via /dev/hidg0: ${e.message}")
                    logToFile("Error injecting '$char': ${e.message}")
                    // Continue with next character instead of failing completely
                }
            }
            
            // CRITICAL: Final flush after string is complete to ensure all chars are sent
            try {
                hidg0OutputStream?.flush()
                delay(50) // Extra delay after final flush to ensure buffer is cleared
                Log.d(TAG, "✓ Final flush completed after ${text.length} characters")
            } catch (e: Exception) {
                Log.w(TAG, "Final flush failed: ${e.message}")
            }
            
            logToFile("Finished typing string (${text.length} characters)")
            return
        }
        
        // PRIORITY 2: Use /dev/input/eventX device
        // Re-detect USB HID device if needed
        if (usbHidDevice == null) {
            usbHidDevice = findUsbHidDevice()
        }
        
        if (usbHidDevice != null) {
            // Send each character to USB HID device (connected PC)
            // Add timeout per character to prevent hanging
            for (char in text) {
                try {
                    withTimeoutOrNull(2000) {
                        sendCharToUsbHid(char)
                    } ?: run {
                        Log.w(TAG, "Character '$char' injection timed out, skipping")
                    }
                    // No delay - maximum speed
                } catch (e: Exception) {
                    Log.e(TAG, "Error injecting character '$char': ${e.message}")
                    // Continue with next character instead of failing completely
                }
            }
        } else {
            val errorMsg = buildString {
                appendLine("USB HID device not found!")
                appendLine("")
                appendLine("Solutions:")
                appendLine("1. Enable USB HID keyboard in USB Gadget Tool app first")
                appendLine("2. Make sure phone is connected to PC via USB")
                appendLine("3. Check if /dev/hidg0 exists: adb shell ls -l /dev/hidg*")
            }
            Log.e(TAG, errorMsg)
            throw Exception(errorMsg)
        }
    }
    
    suspend fun injectEnter() {
        Log.d(TAG, "Pressing Enter on PC")
        // ADB mode removed - must use USB HID gadget
        
        // Use timeout to prevent hanging
        try {
            withTimeoutOrNull(2000) { // 2 second timeout
                // PRIORITY 1: Use /dev/hidg0 if available
                if (hidg0Device != null && hidg0Device!!.exists()) {
                    try {
                        val enterReport = byteArrayOf(0x00, 0x00, 0x28.toByte(), 0x00, 0x00, 0x00, 0x00, 0x00) // Enter key
                        val releaseReport = byteArrayOf(0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00)
                        
                        // Try direct stream first, fallback to root method if SELinux blocks
                        var enterSuccess = false
                        if (hidg0OutputStream != null) {
                            try {
                                hidg0OutputStream!!.write(enterReport, 0, 8)
                                hidg0OutputStream!!.flush()
                                val msg = "🔵 WROTE ENTER PRESS"
                                Log.e(TAG, msg)
                                logToFile(msg)
                                enterSuccess = true
                            } catch (e: IOException) {
                                Log.w(TAG, "Direct Enter write failed, using root method: ${e.message}")
                            }
                        }
                        
                        // Fallback: Use root shell (bypasses SELinux)
                        if (!enterSuccess) {
                            writeHidReportViaRoot(enterReport, "Enter press")
                        }
                        
                        delay(200) // Increased even more - Windows needs significant time to register Enter
                        
                        var releaseSuccess = false
                        if (hidg0OutputStream != null) {
                            try {
                                hidg0OutputStream!!.write(releaseReport, 0, 8)
                                hidg0OutputStream!!.flush()
                                val msg = "🔵 WROTE ENTER RELEASE"
                                Log.e(TAG, msg)
                                logToFile(msg)
                                releaseSuccess = true
                            } catch (e: IOException) {
                                Log.w(TAG, "Direct Enter release failed, using root method: ${e.message}")
                            }
                        }
                        
                        // Fallback: Use root shell
                        if (!releaseSuccess) {
                            writeHidReportViaRoot(releaseReport, "Enter release")
                        }
                        
                        // Final flush to ensure Enter is processed
                        try {
                            hidg0OutputStream?.flush()
                            delay(200) // Extra delay after Enter - critical for reliability
                            Log.d(TAG, "✓ Enter key completed and flushed")
                        } catch (e: Exception) {
                            delay(200)
                        }
                        
                        // CRITICAL: Send Enter a SECOND time to ensure Windows receives it
                        // Some USB stacks drop occasional keys - redundant send prevents this
                        delay(50)
                        try {
                            if (hidg0OutputStream != null) {
                                hidg0OutputStream!!.write(enterReport, 0, 8)
                                hidg0OutputStream!!.flush()
                                delay(50)
                                hidg0OutputStream!!.write(releaseReport, 0, 8)
                                hidg0OutputStream!!.flush()
                                delay(100)
                                Log.d(TAG, "✓ Sent redundant Enter for reliability")
                            }
                        } catch (e: Exception) {
                            // Ignore errors on redundant send
                        }
                        
                        return@withTimeoutOrNull
                    } catch (e: Exception) {
                        val errorMsg = "Error sending Enter via /dev/hidg0: ${e.message}"
                        Log.e(TAG, errorMsg)
                        logToFile(errorMsg)
                        throw e
                    }
                }
                
                // PRIORITY 2: Use /dev/input/eventX
                if (usbHidDevice != null) {
                    sendKeyEventToUsbHid(28) // Enter key
                } else {
                    throw Exception("USB HID device not found")
                }
            } ?: run {
                Log.w(TAG, "Enter key injection timed out after 2 seconds")
                throw Exception("Enter key injection timed out")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error in injectEnter: ${e.message}")
            throw e
        }
    }
    
    suspend fun injectGUI() {
        Log.d(TAG, "Pressing Windows key on PC")
        // ADB mode removed - must use USB HID gadget
        
        // PRIORITY 1: Use /dev/hidg0 if available
        if (hidg0Device != null && hidg0Device!!.exists()) {
            try {
                // Windows key = Left GUI modifier (0x08)
                val winReport = byteArrayOf(0x08.toByte(), 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00)
                val releaseReport = byteArrayOf(0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00)
                
                // Try direct stream first, fallback to root method if SELinux blocks
                var winSuccess = false
                if (hidg0OutputStream != null) {
                    try {
                        hidg0OutputStream!!.write(winReport)
                        hidg0OutputStream!!.flush()
                        Log.d(TAG, "✓ Wrote Windows key press")
                        winSuccess = true
                    } catch (e: IOException) {
                        Log.w(TAG, "Direct Windows key write failed, using root method: ${e.message}")
                    }
                }
                
                // Fallback: Use root shell
                if (!winSuccess) {
                    writeHidReportViaRoot(winReport, "Windows key press")
                }
                
                delay(100) // Increased - Windows needs time to register GUI key
                
                var releaseSuccess = false
                if (hidg0OutputStream != null) {
                    try {
                        hidg0OutputStream!!.write(releaseReport)
                        hidg0OutputStream!!.flush()
                        Log.d(TAG, "✓ Wrote Windows key release")
                        releaseSuccess = true
                    } catch (e: IOException) {
                        Log.w(TAG, "Direct Windows key release failed, using root method: ${e.message}")
                    }
                }
                
                // Fallback: Use root shell
                if (!releaseSuccess) {
                    writeHidReportViaRoot(releaseReport, "Windows key release")
                }
                
                // Final flush and delay for GUI key
                try {
                    hidg0OutputStream?.flush()
                    delay(200) // Extra delay after GUI key
                    Log.d(TAG, "✓ GUI key completed and flushed")
                } catch (e: Exception) {
                    delay(200)
                }
                
                Log.d(TAG, "✓ Sent Windows key via /dev/hidg0")
                return
            } catch (e: Exception) {
                Log.e(TAG, "Error sending Windows key via /dev/hidg0: ${e.message}")
            }
        }
        
        // PRIORITY 2: Use /dev/input/eventX
        if (usbHidDevice != null) {
            sendKeyEventToUsbHid(125) // Left Meta/Windows key
        } else {
            throw Exception("USB HID device not found")
        }
    }
    
    /**
     * Send Windows key + another key combination (e.g., Windows+R)
     * This keeps Windows key held while pressing the other key
     */
    suspend fun injectGUIWithKey(key: Char) {
        Log.e(TAG, "🔵🔵🔵 PRESSING Windows+$key on PC 🔵🔵🔵")
        
        // PRIORITY 1: Use /dev/hidg0 if available
        if (hidg0Device != null && hidg0Device!!.exists()) {
            try {
                // Get HID key code for the character (lowercase for HID codes)
                val keyLower = key.lowercaseChar()
                val hidKeyCode = charToHidKeyCode(keyLower)
                if (hidKeyCode == 0) {
                    Log.e(TAG, "❌ Cannot send Windows+$key - unsupported character")
                    return
                }
                
                Log.e(TAG, "🔵 Key '$key' -> HID code: 0x${hidKeyCode.toString(16)}")
                
                // Press Windows key + key: [modifier=0x08, 0, keycode, 0, 0, 0, 0, 0]
                val pressReport = byteArrayOf(
                    0x08.toByte(),           // Windows key modifier (Left GUI)
                    0x00,                    // Reserved (must be 0)
                    hidKeyCode.toByte(),     // Key code
                    0x00, 0x00, 0x00, 0x00, 0x00  // Padding (must be 0)
                )
                
                // Release both: [0, 0, 0, 0, 0, 0, 0, 0]
                val releaseReport = byteArrayOf(0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00)
                
                Log.e(TAG, "🔵 Press report: ${pressReport.joinToString(" ") { "%02x".format(it) }}")
                
                // Write press report - CRITICAL: Must send press first
                var pressSuccess = false
                if (hidg0OutputStream != null) {
                    try {
                        hidg0OutputStream!!.write(pressReport, 0, 8)
                        hidg0OutputStream!!.flush()
                        Log.e(TAG, "✓✓✓ Wrote Windows+$key PRESS via direct stream")
                        pressSuccess = true
                    } catch (e: IOException) {
                        Log.w(TAG, "Direct Windows+$key write failed, using root method: ${e.message}")
                    }
                }
                
                if (!pressSuccess) {
                    Log.e(TAG, "🔵 Using root method for Windows+$key press")
                    writeHidReportViaRoot(pressReport, "Windows+$key press")
                }
                
                // CRITICAL: Windows needs time to recognize the modifier+key combination
                // Hold the key combination longer for Windows to register
                delay(150) // Increased - Windows needs significant time to recognize modifier+key combination
                
                // Send press report AGAIN for redundancy (Windows sometimes misses first press)
                if (hidg0OutputStream != null) {
                    try {
                        hidg0OutputStream!!.write(pressReport, 0, 8)
                        hidg0OutputStream!!.flush()
                        Log.e(TAG, "✓✓✓ Sent Windows+$key PRESS again for redundancy")
                    } catch (e: Exception) {
                        // Ignore
                    }
                }
                delay(100) // Hold a bit longer
                
                // Write release report
                var releaseSuccess = false
                if (hidg0OutputStream != null) {
                    try {
                        hidg0OutputStream!!.write(releaseReport, 0, 8)
                        hidg0OutputStream!!.flush()
                        Log.e(TAG, "✓✓✓ Wrote Windows+$key RELEASE via direct stream")
                        releaseSuccess = true
                    } catch (e: IOException) {
                        Log.w(TAG, "Direct Windows+$key release failed, using root method: ${e.message}")
                    }
                }
                
                if (!releaseSuccess) {
                    Log.e(TAG, "🔵 Using root method for Windows+$key release")
                    writeHidReportViaRoot(releaseReport, "Windows+$key release")
                }
                
                // Send release multiple times to ensure Windows processes it
                delay(50)
                if (hidg0OutputStream != null) {
                    try {
                        hidg0OutputStream!!.write(releaseReport, 0, 8)
                        hidg0OutputStream!!.flush()
                    } catch (e: Exception) {
                        // Ignore
                    }
                }
                
                delay(200) // Extra delay after release to ensure Windows processes the key combination
                Log.e(TAG, "✓✓✓ COMPLETED Windows+$key via /dev/hidg0")
                return
            } catch (e: Exception) {
                Log.e(TAG, "❌ Error sending Windows+$key via /dev/hidg0: ${e.message}", e)
            }
        }
        
        // PRIORITY 2: Use /dev/input/eventX (not ideal for combinations, but fallback)
        if (usbHidDevice != null) {
            // Send Windows key, then key, then release both
            sendKeyEventToUsbHid(125) // Windows key
            delay(10)
            sendCharToUsbHid(key)
            delay(10)
            // Release handled by sendCharToUsbHid
        } else {
            throw Exception("USB HID device not found")
        }
    }
    
    private fun findUsbHidDevice(): String? {
        return try {
            Log.d(TAG, "=== Searching for USB HID device ===")
            
            // Test root access first - this should trigger permission prompt
            Log.d(TAG, "Testing root access - you should see a root permission prompt!")
            val rootTest = executeRootCommand("id")
            if (!rootTest) {
                Log.e(TAG, "❌ Root access failed!")
                Log.e(TAG, "❌ Make sure:")
                Log.e(TAG, "   1. Phone is rooted (Magisk/SuperSU installed)")
                Log.e(TAG, "   2. Grant root permission when prompted")
                Log.e(TAG, "   3. Check 'Remember' in SuperSU/Magisk")
                return null
            }
            
            // Verify we actually got root (uid should be 0)
            val idCheck = try {
                val idProcess = Runtime.getRuntime().exec(arrayOf("su", "-c", "id"))
                val idReader = BufferedReader(InputStreamReader(idProcess.inputStream))
                val idOutput = idReader.readLine()
                idReader.close()
                idProcess.waitFor()
                idOutput?.contains("uid=0") == true
            } catch (e: Exception) {
                false
            }
            
            if (!idCheck) {
                Log.e(TAG, "❌ Root access test passed but uid is not 0 - root may not be working correctly")
            } else {
                Log.d(TAG, "✓ Root access confirmed (uid=0)")
            }
            
            // Try to enable USB HID gadget first
            Log.d(TAG, "Attempting to enable USB HID gadget...")
            val gadgetEnabled = enableUsbHidGadget()
            if (gadgetEnabled) {
                Log.d(TAG, "✓ USB HID gadget enabled, waiting for device to appear...")
                Thread.sleep(3000) // Wait longer for device to be created
                
                // Force re-scan devices after enabling
                val devicesAfterEnable = mutableListOf<String>()
                try {
                    val rescanProcess = Runtime.getRuntime().exec(arrayOf("su", "-c", "ls /dev/input/event*"))
                    val rescanReader = BufferedReader(InputStreamReader(rescanProcess.inputStream))
                    devicesAfterEnable.addAll(rescanReader.readLines().filter { it.startsWith("/dev/input/event") })
                    rescanReader.close()
                    rescanProcess.waitFor()
                    Log.d(TAG, "After enabling, found ${devicesAfterEnable.size} devices: ${devicesAfterEnable.joinToString()}")
                } catch (e: Exception) {
                    Log.w(TAG, "Error rescanning devices: ${e.message}")
                }
            } else {
                Log.w(TAG, "⚠ Failed to enable USB HID gadget (may be permission issue)")
                Log.w(TAG, "⚠ Checking if USB HID gadget was enabled by another app...")
                Log.w(TAG, "⚠ If you have 'USB Keyboard' app installed, enable it first, then run this app")
                Thread.sleep(1000) // Give time for other apps' devices to be detected
            }
            
            // Check if /dev/input exists
            val inputExists = executeRootCommand("test -d /dev/input")
            if (!inputExists) {
                Log.e(TAG, "❌ /dev/input directory does not exist!")
                return null
            }
            Log.d(TAG, "✓ /dev/input directory exists")
            
            val devices = mutableListOf<String>()
            
            // Method 1: Try ls with array syntax (more reliable)
            try {
                val process1 = Runtime.getRuntime().exec(arrayOf("su", "-c", "ls /dev/input/event*"))
                val reader1 = BufferedReader(InputStreamReader(process1.inputStream))
                val error1 = BufferedReader(InputStreamReader(process1.errorStream))
                val output1 = reader1.readLines()
                val errors1 = error1.readLines()
                reader1.close()
                error1.close()
                process1.waitFor()
                
                devices.addAll(output1.filter { it.startsWith("/dev/input/event") })
                if (errors1.isNotEmpty() && !errors1.all { it.contains("No such file") }) {
                    Log.d(TAG, "Method 1 errors: ${errors1.joinToString()}")
                }
                Log.d(TAG, "Method 1 found: ${devices.size} devices")
            } catch (e: Exception) {
                Log.w(TAG, "Method 1 failed: ${e.message}")
            }
            
            // Method 2: Try find command
            if (devices.isEmpty()) {
                try {
                    val process2 = Runtime.getRuntime().exec(arrayOf("su", "-c", "find /dev/input -name 'event*' -type c"))
                    val reader2 = BufferedReader(InputStreamReader(process2.inputStream))
                    val output2 = reader2.readLines().filter { it.startsWith("/dev/input/event") }
                    reader2.close()
                    process2.waitFor()
                    devices.addAll(output2)
                    Log.d(TAG, "Method 2 (find) found: ${output2.size} devices")
                } catch (e: Exception) {
                    Log.w(TAG, "Method 2 failed: ${e.message}")
                }
            }
            
            // Method 3: Direct device check (test each event device individually)
            if (devices.isEmpty()) {
                Log.d(TAG, "Method 3: Testing individual devices...")
                for (i in 0..15) {
                    val devicePath = "/dev/input/event$i"
                    try {
                        val testProcess = Runtime.getRuntime().exec(arrayOf("su", "-c", "test -c '$devicePath' && echo '$devicePath'"))
                        val testReader = BufferedReader(InputStreamReader(testProcess.inputStream))
                        val result = testReader.readLine()
                        testReader.close()
                        testProcess.waitFor()
                        if (result == devicePath) {
                            devices.add(devicePath)
                            Log.d(TAG, "Found device via direct check: $devicePath")
                        }
                    } catch (e: Exception) {
                        // Device doesn't exist, continue
                    }
                }
            }
            
            // Remove duplicates
            val uniqueDevices = devices.distinct()
            Log.d(TAG, "Total found: ${uniqueDevices.size} input devices: ${uniqueDevices.joinToString()}")
            
            if (uniqueDevices.isEmpty()) {
                Log.e(TAG, "❌ No input devices found at all!")
                Log.e(TAG, "This may mean:")
                Log.e(TAG, "1. Phone is not connected to PC")
                Log.e(TAG, "2. USB OTG is not enabled")
                Log.e(TAG, "3. Phone doesn't support USB HID gadget mode")
                return null
            }
            
            // Check each device for USB/keyboard capabilities
            // PRIORITY: Look for USB HID gadget devices first!
            val deviceInfo = mutableListOf<Triple<String, String, Boolean>>() // device, name, isUsbHidGadget
            
            for (device in uniqueDevices) {
                if (device.startsWith("/dev/input/event")) {
                    val eventNum = device.replace("/dev/input/event", "")
                    
                    try {
                        // Try multiple paths to get device name
                        var deviceName = "unknown"
                        
                        // Method 1: Standard path
                        try {
                            val nameProcess1 = Runtime.getRuntime().exec(arrayOf("su", "-c", "cat /sys/class/input/event$eventNum/device/name 2>/dev/null"))
                            val nameReader1 = BufferedReader(InputStreamReader(nameProcess1.inputStream))
                            val name1 = nameReader1.readLine()?.trim()
                            nameReader1.close()
                            nameProcess1.waitFor()
                            if (!name1.isNullOrEmpty() && name1 != "unknown") {
                                deviceName = name1
                            }
                        } catch (e: Exception) {
                            Log.d(TAG, "Method 1 failed for event$eventNum: ${e.message}")
                        }
                        
                        // Method 2: Alternative path (some devices)
                        if (deviceName == "unknown") {
                            try {
                                val nameProcess2 = Runtime.getRuntime().exec(arrayOf("su", "-c", "cat /sys/class/input/input$eventNum/name 2>/dev/null"))
                                val nameReader2 = BufferedReader(InputStreamReader(nameProcess2.inputStream))
                                val name2 = nameReader2.readLine()?.trim()
                                nameReader2.close()
                                nameProcess2.waitFor()
                                if (!name2.isNullOrEmpty()) {
                                    deviceName = name2
                                }
                            } catch (e: Exception) {
                                Log.d(TAG, "Method 2 failed for event$eventNum: ${e.message}")
                            }
                        }
                        
                        // Method 3: Use getevent to identify device type
                        if (deviceName == "unknown") {
                            try {
                                val geteventProcess = Runtime.getRuntime().exec(arrayOf("su", "-c", "getevent -i /dev/input/event$eventNum 2>&1 | head -5"))
                                val geteventReader = BufferedReader(InputStreamReader(geteventProcess.inputStream))
                                val geteventOutput = geteventReader.readText()
                                geteventReader.close()
                                geteventProcess.destroy()
                                
                                // Try to extract device name from getevent output
                                val nameMatch = Regex("name:\\s*\"([^\"]+)\"").find(geteventOutput)
                                if (nameMatch != null) {
                                    deviceName = nameMatch.groupValues[1]
                                }
                            } catch (e: Exception) {
                                Log.d(TAG, "Method 3 (getevent) failed for event$eventNum: ${e.message}")
                            }
                        }
                        
                        // Check if this is a USB HID gadget device
                        var isUsbHidGadget = false
                        try {
                            // Method 1: Check device name for USB HID indicators
                            val nameLower = deviceName.lowercase()
                            isUsbHidGadget = nameLower.contains("hid") ||
                                            nameLower.contains("gadget") ||
                                            nameLower.contains("usb keyboard") ||
                                            nameLower.contains("usb") && !nameLower.contains("touchscreen") && !nameLower.contains("sensor")
                            
                            // Method 2: Check device path/symlink for USB gadget indicators
                            if (!isUsbHidGadget) {
                                try {
                                    val devicePath = "/sys/class/input/event$eventNum/device"
                                    val pathCheck = Runtime.getRuntime().exec(arrayOf("su", "-c", "readlink -f $devicePath 2>/dev/null | grep -iE 'gadget|hid|usb.*keyboard' || echo ''"))
                                    val pathReader = BufferedReader(InputStreamReader(pathCheck.inputStream))
                                    val pathOutput = pathReader.readLine()?.trim()
                                    pathReader.close()
                                    pathCheck.waitFor()
                                    
                                    isUsbHidGadget = !pathOutput.isNullOrEmpty()
                                    if (isUsbHidGadget) {
                                        Log.d(TAG, "Found USB HID gadget via path check: $pathOutput")
                                    }
                                } catch (e: Exception) {
                                    // Continue
                                }
                            }
                            
                        } catch (e: Exception) {
                            // Continue
                        }
                        
                        // Get device capabilities (key) - MUST be before using keyCaps in Method 3
                        var keyCaps = 0L
                        try {
                            val keyCapsProcess = Runtime.getRuntime().exec(arrayOf("su", "-c", "cat /sys/class/input/event$eventNum/device/capabilities/key 2>/dev/null || cat /sys/class/input/input$eventNum/capabilities/key 2>/dev/null || echo 0"))
                            val keyCapsReader = BufferedReader(InputStreamReader(keyCapsProcess.inputStream))
                            val keyCapsStr = keyCapsReader.readLine()?.trim()
                            keyCapsReader.close()
                            keyCapsProcess.waitFor()
                            keyCaps = keyCapsStr?.toLongOrNull(16) ?: 0
                        } catch (e: Exception) {
                            Log.d(TAG, "Failed to read key capabilities for event$eventNum: ${e.message}")
                        }
                        
                        // Method 3: Check if device is created by USB gadget (check parent device)
                        // Now we can use keyCaps since it's been read above
                        if (!isUsbHidGadget) {
                            // Check if device path contains USB gadget indicators
                            try {
                                val devicePath = "/sys/class/input/event$eventNum/device"
                                val realPath = Runtime.getRuntime().exec(arrayOf("su", "-c", "readlink -f $devicePath 2>/dev/null"))
                                val realPathReader = BufferedReader(InputStreamReader(realPath.inputStream))
                                val realPathOutput = realPathReader.readLine()?.trim()
                                realPathReader.close()
                                realPath.waitFor()
                                
                                if (!realPathOutput.isNullOrEmpty()) {
                                    val pathLower = realPathOutput.lowercase()
                                    // Check if path contains USB gadget indicators
                                    if (pathLower.contains("gadget") || 
                                        pathLower.contains("configfs") ||
                                        (pathLower.contains("usb") && pathLower.contains("hid"))) {
                                        isUsbHidGadget = true
                                        Log.d(TAG, "Found USB HID gadget via real path: $realPathOutput")
                                    }
                                }
                            } catch (e: Exception) {
                                // Continue
                            }
                        }
                        
                        // Check if device can send keys (has keyboard capabilities)
                        val canSendKeys = keyCaps > 0
                        
                        // Check if it's phone's internal device (we want to avoid these)
                        val isPhoneInternal = deviceName.lowercase().contains("touchscreen") ||
                                             deviceName.lowercase().contains("sensor") ||
                                             deviceName.lowercase().contains("goodix") ||
                                             deviceName.lowercase().contains("qpnp") ||
                                             deviceName.lowercase().contains("gpio") ||
                                             deviceName.lowercase().contains("snd-card") ||
                                             deviceName.lowercase().contains("headset") ||
                                             deviceName.lowercase().contains("button jack") ||
                                             (deviceName.lowercase().contains("keyboard") && !deviceName.lowercase().contains("usb")) ||
                                             (eventNum.toIntOrNull() ?: 0) < 4 // Usually event0-3 are phone internal
                        
                        val deviceType = if (isUsbHidGadget) "USB_HID_GADGET" 
                                        else if (isPhoneInternal) "PHONE_INTERNAL" 
                                        else "UNKNOWN"
                        
                        Log.d(TAG, "Device $device: name='$deviceName', keyCaps=0x${keyCaps.toString(16)}, type=$deviceType, canSendKeys=$canSendKeys")
                        
                        deviceInfo.add(Triple(device, deviceName, isUsbHidGadget))
                        
                        // PRIORITY 1: USB HID Gadget devices (these send to PC!)
                        // ONLY use devices that are clearly USB HID gadgets - never use phone internal devices
                        // CRITICAL: Must pass ALL checks to be used
                        if (isUsbHidGadget && canSendKeys && !isPhoneInternal) {
                            // DOUBLE-CHECK: Verify device path contains USB gadget indicators
                            var verifiedGadget = false
                            try {
                                val devicePath = "/sys/class/input/event$eventNum/device"
                                val realPath = Runtime.getRuntime().exec(arrayOf("su", "-c", "readlink -f $devicePath 2>/dev/null"))
                                val realPathReader = BufferedReader(InputStreamReader(realPath.inputStream))
                                val realPathOutput = realPathReader.readLine()?.trim() ?: ""
                                realPathReader.close()
                                realPath.waitFor()
                                
                                val pathLower = realPathOutput.lowercase()
                                verifiedGadget = pathLower.contains("gadget") || 
                                                pathLower.contains("configfs") ||
                                                (pathLower.contains("usb") && pathLower.contains("hid"))
                                
                                if (verifiedGadget) {
                                    Log.d(TAG, "✓✓✓ VERIFIED USB HID GADGET device: $device ($deviceName)")
                                    Log.d(TAG, "Device path: $realPathOutput")
                                    Log.d(TAG, "This device WILL send keystrokes to PC!")
                                    return device
                                } else {
                                    Log.w(TAG, "Device marked as gadget but path doesn't verify: $realPathOutput")
                                }
                            } catch (e: Exception) {
                                Log.w(TAG, "Could not verify device path: ${e.message}")
                            }
                        }
                        
                        // PRIORITY 2: REMOVED - Don't use any device that isn't explicitly verified as USB HID gadget
                        // This prevents accidentally using phone-internal devices
                    } catch (e: Exception) {
                        Log.w(TAG, "Error checking device $device: ${e.message}")
                    }
                }
            }
            
            // Log all devices found for debugging
            Log.w(TAG, "=== Device Analysis ===")
            for ((device, name, isGadget) in deviceInfo) {
                val gadgetStatus = if (isGadget) "✓ USB HID GADGET" else "✗ Phone Internal/Unknown"
                Log.w(TAG, "$device: $name - $gadgetStatus")
            }
            
            // CRITICAL: Don't use phone-internal devices - fail if no USB HID gadget found
            Log.e(TAG, "❌❌❌ No USB HID Gadget device found!")
            Log.e(TAG, "❌ Will NOT use phone-internal devices (keystrokes would go to phone screen)")
            Log.e(TAG, "❌ Make sure:")
            Log.e(TAG, "   1. USB Gadget Tool has HID Keyboard enabled")
            Log.e(TAG, "   2. Phone is connected to PC via USB")
            Log.e(TAG, "   3. Check if /dev/hidg* device exists")
            logToFile("❌ No USB HID Gadget found - refusing to use phone-internal device")
            
            // Method 2: Check for USB gadget support
            try {
                val gadgetProcess = Runtime.getRuntime().exec(arrayOf("su", "-c", "ls /sys/class/udc/ 2>/dev/null"))
                val gadgetReader = BufferedReader(InputStreamReader(gadgetProcess.inputStream))
                val udcDevices = gadgetReader.readLines().filter { it.isNotBlank() }
                gadgetReader.close()
                gadgetProcess.waitFor()
                
                if (udcDevices.isNotEmpty()) {
                    Log.d(TAG, "Found USB Device Controller (UDC): ${udcDevices.joinToString()}")
                    Log.d(TAG, "USB gadget hardware is available!")
                    
                    // Check if USB HID gadget function is configured
                    try {
                        val functionsProcess = Runtime.getRuntime().exec(arrayOf("su", "-c", "ls /sys/kernel/config/usb_gadget/ 2>/dev/null"))
                        val functionsReader = BufferedReader(InputStreamReader(functionsProcess.inputStream))
                        val functions = functionsReader.readLines().filter { it.isNotBlank() }
                        functionsReader.close()
                        functionsProcess.waitFor()
                        
                        if (functions.isNotEmpty()) {
                            Log.d(TAG, "USB gadget functions found: ${functions.joinToString()}")
                            for (func in functions) {
                                try {
                                    val hidCheck = Runtime.getRuntime().exec(arrayOf("su", "-c", "ls /sys/kernel/config/usb_gadget/$func/functions/ 2>/dev/null"))
                                    val hidReader = BufferedReader(InputStreamReader(hidCheck.inputStream))
                                    val hidFuncs = hidReader.readLines().filter { it.contains("hid") }
                                    hidReader.close()
                                    hidCheck.waitFor()
                                    
                                    if (hidFuncs.isNotEmpty()) {
                                        Log.d(TAG, "✓ USB HID gadget function is configured: $func")
                                        Log.w(TAG, "⚠ But no /dev/input/eventX device found for it")
                                        Log.w(TAG, "⚠ You may need to enable USB HID gadget mode manually")
                                    }
                                } catch (e: Exception) {
                                    // Continue
                                }
                            }
                        } else {
                            Log.w(TAG, "⚠ USB gadget hardware exists but no functions configured")
                            Log.w(TAG, "⚠ You need to configure USB HID gadget function")
                        }
                    } catch (e: Exception) {
                        Log.d(TAG, "Could not check USB gadget functions: ${e.message}")
                    }
                } else {
                    Log.w(TAG, "⚠ No USB Device Controller (UDC) found")
                    Log.w(TAG, "⚠ Your phone may not support USB gadget mode")
                }
            } catch (e: Exception) {
                Log.d(TAG, "Could not check USB gadget: ${e.message}")
            }
            
            // DO NOT use fallback to phone's internal devices!
            // If no USB HID gadget found, fail instead of using phone's touchscreen
            Log.e(TAG, "❌ No USB HID Gadget device found!")
            Log.e(TAG, "❌ USB HID gadget may not be enabled or device not created")
            Log.e(TAG, "❌ Check Logcat above for USB HID gadget enable status")
            Log.e(TAG, "❌ Will NOT use phone's internal device (would send to phone, not PC)")
            
            // Suggest checking USB HID gadget status
            try {
                val gadgetCheck = Runtime.getRuntime().exec(arrayOf("su", "-c", "ls /sys/kernel/config/usb_gadget/ 2>/dev/null || echo 'none'"))
                val gadgetCheckReader = BufferedReader(InputStreamReader(gadgetCheck.inputStream))
                val gadgets = gadgetCheckReader.readLines().filter { it.isNotBlank() && it != "none" }
                gadgetCheckReader.close()
                gadgetCheck.waitFor()
                
                if (gadgets.isNotEmpty()) {
                    Log.w(TAG, "USB gadgets found: ${gadgets.joinToString()}")
                    Log.w(TAG, "But no /dev/input/eventX device detected for it")
                    Log.w(TAG, "Try: 1) Unplug and replug USB cable")
                    Log.w(TAG, "    2) Check if USB HID function is properly configured")
                    Log.w(TAG, "    3) Check Windows Device Manager for HID Keyboard device")
                } else {
                    Log.w(TAG, "No USB gadgets configured - USB HID gadget enable may have failed")
                    Log.w(TAG, "Check earlier logs for USB HID gadget enable errors")
                }
            } catch (e: Exception) {
                // Ignore
            }
            
            return null
        } catch (e: Exception) {
            Log.e(TAG, "Error finding USB HID device: ${e.message}", e)
            null
        }
    }
    
    private fun tryDevice(device: String): String? {
        return try {
            val eventNum = device.replace("/dev/input/event", "")
            val nameProcess = Runtime.getRuntime().exec("su -c 'cat /sys/class/input/event$eventNum/device/name 2>/dev/null'")
            val nameReader = BufferedReader(InputStreamReader(nameProcess.inputStream))
            val deviceName = nameReader.readLine() ?: "unknown"
            nameReader.close()
            nameProcess.waitFor()
            Log.d(TAG, "Trying device: $device ($deviceName)")
            device
        } catch (e: Exception) {
            null
        }
    }
    
    /**
     * Send character directly to /dev/hidg0 (created by USB Gadget Tool)
     * This is simpler and faster than using sendevent
     */
    private suspend fun sendCharToHidg0(char: Char) {
        hidg0Device?.let { device ->
            try {
                // Get HID key code for the character
                val hidKeyCode = charToHidKeyCode(char)
                if (hidKeyCode == 0) {
                    val errorMsg = "Character '$char' (code: ${char.code}) not mapped to HID key code - SKIPPING"
                    Log.w(TAG, errorMsg)
                    logToFile(errorMsg)
                    return
                }
                
                // HID keyboard report format: 8 bytes
                // Byte 0: Modifier keys (Ctrl, Shift, Alt, etc.)
                // Byte 1: Reserved (must be 0)
                // Bytes 2-7: Key codes (up to 6 keys)
                
                // Check if we need Shift modifier (for uppercase/special chars)
                val needsShift = char.isUpperCase() || isSpecialCharNeedingShift(char)
                val modifier = if (needsShift) 0x02.toByte() else 0x00.toByte()
                
                // Log special characters for debugging
                if (isSpecialCharNeedingShift(char)) {
                    logToFile("Special char '$char' needs SHIFT, HID code: 0x${hidKeyCode.toString(16)}")
                }
                
                // Press key: [modifier, 0, keycode, 0, 0, 0, 0, 0]
                val pressReport = byteArrayOf(
                    modifier,           // Modifier keys
                    0x00,               // Reserved (must be 0)
                    hidKeyCode.toByte(), // Key code
                    0x00, 0x00, 0x00, 0x00, 0x00  // Padding (must be 0)
                )
                
                // Release key: [0, 0, 0, 0, 0, 0, 0, 0]
                val releaseReport = byteArrayOf(0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00)
                
                // For Windows compatibility, we need to:
                // 1. Keep file open during write (don't close immediately)
                // 2. Use longer delays
                // 3. Ensure proper synchronization
                
                // Write press report - try direct stream first, fallback to root method
                // Match Flipper Zero speed: no delays, immediate press+release
                // Reduced logging for speed (only log occasionally)
                if (hidg0OutputStream != null) {
                    // Use direct stream (faster, preferred method)
                    try {
                        hidg0OutputStream!!.write(pressReport, 0, 8)
                        hidg0OutputStream!!.flush()
                        // Minimal logging for speed - only log occasionally
                        if (char.code % 200 == 0) {
                            val pressMsg = "🔵 WROTE PRESS: char='$char'"
                            Log.d(TAG, pressMsg)
                            logToFile(pressMsg)
                        }
                    } catch (e: IOException) {
                        Log.w(TAG, "Direct write failed (SELinux?), trying root method: ${e.message}")
                        // Fall through to root method
                        writeHidReportViaRoot(pressReport, "press for '$char'")
                    }
                } else {
                    // Stream not available - use root method
                    writeHidReportViaRoot(pressReport, "press for '$char'")
                }
                
                // No delay - send release immediately (Flipper Zero speed)
                
                // Write release report - critical for Windows
                if (hidg0OutputStream != null) {
                    try {
                        hidg0OutputStream!!.write(releaseReport, 0, 8)
                        hidg0OutputStream!!.flush()
                        // Minimal logging for speed
                        if (char.code % 200 == 0) {
                            val releaseMsg = "🔵 WROTE RELEASE for char '$char'"
                            Log.d(TAG, releaseMsg)
                            logToFile(releaseMsg)
                        }
                    } catch (e: IOException) {
                        Log.w(TAG, "Direct release write failed, using root method: ${e.message}")
                        writeHidReportViaRoot(releaseReport, "release for '$char'")
                    }
                } else {
                    writeHidReportViaRoot(releaseReport, "release for '$char'")
                }
                
                // No delay - maximum typing speed (matching Flipper Zero)
                
                Log.d(TAG, "✓ Sent character '$char' (HID code: $hidKeyCode) via /dev/hidg0")
            } catch (e: Exception) {
                Log.e(TAG, "Error writing to /dev/hidg0: ${e.message}", e)
                throw Exception("Failed to write to /dev/hidg0: ${e.message}")
            }
        } ?: throw Exception("/dev/hidg0 device not available")
    }
    
    /**
     * Write HID report via root shell (bypasses SELinux restrictions)
     * Uses printf to write binary data directly - this works even when SELinux blocks direct access
     */
    private fun writeHidReportViaRoot(report: ByteArray, description: String) {
        try {
            // Convert bytes to printf format: \x00\x01\x02...
            val hexString = report.joinToString("") { "\\x%02x".format(it) }
            val command = "printf '$hexString' > ${hidg0Device!!.absolutePath} 2>/dev/null"
            val success = executeRootCommand(command)
            if (success) {
                val msg = "🔵 WROTE via root: $description"
                Log.d(TAG, msg)
                logToFile(msg)
            } else {
                val errorMsg = "❌ Root write failed: $description"
                Log.e(TAG, errorMsg)
                logToFile(errorMsg)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error in root write: ${e.message}")
            logToFile("Error in root write: ${e.message}")
        }
    }
    
    /**
     * Release all keys - CRITICAL for preventing stuck keys on Windows
     * Call this when stopping script or disconnecting
     * Sends MANY release reports to force Windows to release all keys
     */
    suspend fun releaseAllKeys() {
        Log.e(TAG, "🔴🔴🔴 RELEASING ALL KEYS - CRITICAL FOR WINDOWS 🔴🔴🔴")
        val releaseReport = byteArrayOf(0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00)
        
        // CRITICAL: Send MANY release reports IMMEDIATELY - Windows is very stubborn
        // First, send releases for ALL possible keys that might be stuck (A-Z, 0-9, common keys)
        val allPossibleKeys = (0x04..0x1D).toList() + listOf(0x1E, 0x1F, 0x20, 0x21, 0x22, 0x23, 0x24, 0x25, 0x26, 0x27, 0x2C, 0x2D, 0x2E)
        try {
            val fos = hidg0OutputStream
            if (fos != null) {
                // Send specific releases for ALL possible keys first (no delays - immediate)
                for (keyCode in allPossibleKeys) {
                    val keyRelease = byteArrayOf(0x00, 0x00, keyCode.toByte(), 0x00, 0x00, 0x00, 0x00, 0x00)
                    try {
                        fos.write(keyRelease, 0, 8)
                        fos.flush()
                    } catch (e: Exception) {
                        // Continue
                    }
                }
                // Then send 50 rapid null release reports (no delays - Windows needs immediate release)
                repeat(50) {
                    try {
                        fos.write(releaseReport, 0, 8)
                        fos.flush()
                        // No delay - send as fast as possible
                    } catch (e: Exception) {
                        // Continue
                    }
                }
                // Then send more with small delays to ensure Windows processes them
                repeat(15) {
                    try {
                        fos.write(releaseReport, 0, 8)
                        fos.flush()
                        delay(2) // Very small delay
                    } catch (e: Exception) {
                        // Continue
                    }
                }
                // Final batch with slightly longer delays
                repeat(10) {
                    try {
                        fos.write(releaseReport, 0, 8)
                        fos.flush()
                        delay(5) // Small delay
                    } catch (e: Exception) {
                        // Continue
                    }
                }
                Log.e(TAG, "✓✓✓ Released all keys via /dev/hidg0 (sent 85+ release reports)")
            } else {
                Log.w(TAG, "⚠ hidg0OutputStream is null - using root method")
                // Use root shell method (bypasses SELinux) - send many reports rapidly
                hidg0Device?.let { device ->
                    // Send specific releases for ALL possible keys
                    for (keyCode in allPossibleKeys) {
                        val keyRelease = byteArrayOf(0x00, 0x00, keyCode.toByte(), 0x00, 0x00, 0x00, 0x00, 0x00)
                        writeHidReportViaRoot(keyRelease, "release key 0x${keyCode.toString(16)}")
                    }
                    // Send 50 rapid null releases first
                    repeat(50) {
                        writeHidReportViaRoot(releaseReport, "rapid release ${it + 1}/50")
                    }
                    // Then more with small delays
                    repeat(15) {
                        writeHidReportViaRoot(releaseReport, "release report ${it + 1}/15")
                        delay(2)
                    }
                    // Final batch
                    repeat(10) {
                        writeHidReportViaRoot(releaseReport, "final release ${it + 1}/10")
                        delay(5)
                    }
                    Log.e(TAG, "✓ Released all keys via root method (sent 85+ release reports)")
                } ?: Log.e(TAG, "❌ No /dev/hidg0 device available to release keys!")
            }
        } catch (e: Exception) {
            Log.e(TAG, "❌ Error releasing keys: ${e.message}", e)
        }
        
        // Also try via sendevent if available (for /dev/input/eventX devices)
        usbHidDevice?.let { device ->
            try {
                // Send sync event to release any stuck keys
                executeRootCommand("sendevent $device 0 0 0")
                delay(50)
                Log.d(TAG, "✓ Sent sync event to release keys")
            } catch (e: Exception) {
                Log.w(TAG, "Failed to send sync event: ${e.message}")
            }
        }
        
        Log.e(TAG, "🔴🔴🔴 KEY RELEASE COMPLETE 🔴🔴🔴")
    }
    
    /**
     * Close and cleanup resources
     */
    fun cleanup() {
        Log.d(TAG, "Cleaning up KeyInjector...")
        logToFile("=== BadUSB Session Ended ===")
        try {
            // Close log file
            logWriter?.close()
            logWriter = null
            
            // Close the stream
            hidg0OutputStream?.close()
            hidg0OutputStream = null
            Log.d(TAG, "✓ Closed /dev/hidg0 stream")
            logToFile("✓ Cleanup complete")
        } catch (e: Exception) {
            Log.e(TAG, "Error during cleanup: ${e.message}")
            logToFile("❌ Cleanup error: ${e.message}")
        }
    }
    
    /**
     * Get the log file path for reading after disconnecting from HID mode
     */
    fun getLogFilePath(): String? {
        return logFile?.absolutePath
    }
    
    /**
     * Convert character to HID key code (USB HID standard)
     */
    private fun charToHidKeyCode(char: Char): Int {
        // USB HID key codes (different from Linux input key codes)
        // Note: Some characters require SHIFT modifier (handled separately)
        return when (char) {
            // Letters (case-insensitive for HID codes)
            'a', 'A' -> 0x04
            'b', 'B' -> 0x05
            'c', 'C' -> 0x06
            'd', 'D' -> 0x07
            'e', 'E' -> 0x08
            'f', 'F' -> 0x09
            'g', 'G' -> 0x0A
            'h', 'H' -> 0x0B
            'i', 'I' -> 0x0C
            'j', 'J' -> 0x0D
            'k', 'K' -> 0x0E
            'l', 'L' -> 0x0F
            'm', 'M' -> 0x10
            'n', 'N' -> 0x11
            'o', 'O' -> 0x12
            'p', 'P' -> 0x13
            'q', 'Q' -> 0x14
            'r', 'R' -> 0x15
            's', 'S' -> 0x16
            't', 'T' -> 0x17
            'u', 'U' -> 0x18
            'v', 'V' -> 0x19
            'w', 'W' -> 0x1A
            'x', 'X' -> 0x1B
            'y', 'Y' -> 0x1C
            'z', 'Z' -> 0x1D
            // Numbers
            '1' -> 0x1E
            '2' -> 0x1F
            '3' -> 0x20
            '4' -> 0x21
            '5' -> 0x22
            '6' -> 0x23
            '7' -> 0x24
            '8' -> 0x25
            '9' -> 0x26
            '0' -> 0x27
            // Special characters
            ' ' -> 0x2C  // Space
            '\n' -> 0x28  // Enter
            '-' -> 0x2D
            '=' -> 0x2E
            '[' -> 0x2F
            ']' -> 0x30
            '\\' -> 0x31
            ';' -> 0x33
            '\'' -> 0x34
            ',' -> 0x36
            '.' -> 0x37
            '/' -> 0x38
            // Characters that require SHIFT (but we map to base key)
            '!' -> 0x1E  // 1 key (SHIFT+1 = !)
            '@' -> 0x1F  // 2 key (SHIFT+2 = @)
            '#' -> 0x20  // 3 key (SHIFT+3 = #)
            '$' -> 0x21  // 4 key (SHIFT+4 = $) ← FIXED!
            '%' -> 0x22  // 5 key (SHIFT+5 = %)
            '^' -> 0x23  // 6 key (SHIFT+6 = ^)
            '&' -> 0x24  // 7 key (SHIFT+7 = &)
            '*' -> 0x25  // 8 key (SHIFT+8 = *)
            '(' -> 0x26  // 9 key (SHIFT+9 = ()
            ')' -> 0x27  // 0 key (SHIFT+0 = ))
            '_' -> 0x2D  // - key (SHIFT+- = _)
            '+' -> 0x2E  // = key (SHIFT+= = +)
            '{' -> 0x2F  // [ key (SHIFT+[ = {)
            '}' -> 0x30  // ] key (SHIFT+] = })
            '|' -> 0x31  // \ key (SHIFT+\ = |)
            ':' -> 0x33  // ; key (SHIFT+; = :)
            '"' -> 0x34  // ' key (SHIFT+' = ")
            '<' -> 0x36  // , key (SHIFT+, = <)
            '>' -> 0x37  // . key (SHIFT+. = >)
            '?' -> 0x38  // / key (SHIFT+/ = ?)
            else -> {
                // Try lowercase if uppercase didn't match
                val lower = char.lowercaseChar()
                if (lower != char) {
                    charToHidKeyCode(lower)
                } else {
                    0  // Unmapped character
                }
            }
        }
    }
    
    private fun isSpecialCharNeedingShift(char: Char): Boolean {
        return char in "!@#$%^&*()_+{}|:\"<>?"
    }
    
    private suspend fun sendCharToUsbHid(char: Char) {
        // CRITICAL: Verify we have a USB HID gadget device, not phone-internal
        if (usbHidDevice == null) {
            val errorMsg = "❌ No USB HID device available - cannot send keystrokes!"
            Log.e(TAG, errorMsg)
            logToFile(errorMsg)
            throw Exception("No USB HID gadget device - keystrokes would go to phone!")
        }
        
        // Double-check device is not phone-internal
        val deviceName = try {
            val eventNum = usbHidDevice!!.replace("/dev/input/event", "")
            val nameProcess = Runtime.getRuntime().exec(arrayOf("su", "-c", "cat /sys/class/input/event$eventNum/device/name 2>/dev/null"))
            val nameReader = BufferedReader(InputStreamReader(nameProcess.inputStream))
            val name = nameReader.readLine()?.trim() ?: ""
            nameReader.close()
            nameProcess.waitFor()
            name
        } catch (e: Exception) {
            ""
        }
        
        val isPhoneInternal = deviceName.lowercase().contains("touchscreen") ||
                             deviceName.lowercase().contains("sensor") ||
                             deviceName.lowercase().contains("goodix") ||
                             deviceName.lowercase().contains("qpnp") ||
                             deviceName.lowercase().contains("gpio") ||
                             deviceName.lowercase().contains("snd-card") ||
                             deviceName.lowercase().contains("headset") ||
                             deviceName.lowercase().contains("button jack")
        
        if (isPhoneInternal) {
            val errorMsg = "❌❌❌ REFUSING to use phone-internal device: $deviceName"
            Log.e(TAG, errorMsg)
            logToFile(errorMsg)
            throw Exception("Device is phone-internal - keystrokes would go to phone screen!")
        }
        
        // Convert character to key code and send via sendevent
        val keyCode = charToKeyCode(char)
        if (keyCode > 0) {
            sendKeyEventToUsbHid(keyCode)
        } else {
            // For unmapped characters, try direct input
            Log.w(TAG, "Character '$char' not mapped, using input text")
            executeRootCommand("input text \"$char\"")
            delay(10)
        }
    }
    
    private suspend fun sendKeyEventToUsbHid(keyCode: Int) {
        usbHidDevice?.let { device ->
            try {
                // Method 1: Try sendevent (for USB HID gadget devices)
                // Format: sendevent <device> <type> <code> <value>
                // Type 1 = EV_KEY (key event), Type 0 = EV_SYN (sync)
                // Value 1 = press, 0 = release
                
                // Use withTimeoutOrNull to prevent hanging
                val pressSuccess = withTimeoutOrNull(1000) {
                    executeRootCommandWithTimeout("sendevent $device 1 $keyCode 1", 500)
                } ?: false
                
                delay(10)
                
                val releaseSuccess = withTimeoutOrNull(1000) {
                    executeRootCommandWithTimeout("sendevent $device 1 $keyCode 0", 500)
                } ?: false
                
                delay(10)
                
                val syncSuccess = withTimeoutOrNull(1000) {
                    executeRootCommandWithTimeout("sendevent $device 0 0 0", 500)
                } ?: false
                
                if (pressSuccess && releaseSuccess && syncSuccess) {
                    Log.d(TAG, "✓ Sent key $keyCode via sendevent to $device")
                    return
                } else {
                    Log.w(TAG, "sendevent incomplete (press=$pressSuccess, release=$releaseSuccess, sync=$syncSuccess)")
                }
                
                // Method 2: Fallback - try input command (may only work on phone screen)
                Log.w(TAG, "sendevent failed, trying input command...")
                withTimeoutOrNull(1000) {
                    executeRootCommandWithTimeout("input keyevent $keyCode", 500)
                }
                delay(10)
                
            } catch (e: Exception) {
                Log.e(TAG, "Error sending key event: ${e.message}")
                // Last resort: input command with timeout
                try {
                    withTimeoutOrNull(1000) {
                        executeRootCommandWithTimeout("input keyevent $keyCode", 500)
                    }
                } catch (e2: Exception) {
                    Log.e(TAG, "Fallback input command also failed: ${e2.message}")
                }
            }
        } ?: run {
            Log.e(TAG, "No USB HID device available for key injection")
            throw Exception("USB HID device not available")
        }
    }
    
    private fun charToKeyCode(char: Char): Int {
        // Map characters to Linux input key codes
        return when (char.uppercaseChar()) {
            'A' -> 30
            'B' -> 48
            'C' -> 46
            'D' -> 32
            'E' -> 18
            'F' -> 33
            'G' -> 34
            'H' -> 35
            'I' -> 23
            'J' -> 36
            'K' -> 37
            'L' -> 38
            'M' -> 50
            'N' -> 49
            'O' -> 24
            'P' -> 25
            'Q' -> 16
            'R' -> 19
            'S' -> 31
            'T' -> 20
            'U' -> 22
            'V' -> 47
            'W' -> 17
            'X' -> 45
            'Y' -> 21
            'Z' -> 44
            '0' -> 11
            '1' -> 2
            '2' -> 3
            '3' -> 4
            '4' -> 5
            '5' -> 6
            '6' -> 7
            '7' -> 8
            '8' -> 9
            '9' -> 10
            ' ' -> 57  // Space
            '-' -> 12
            '=' -> 13
            '[' -> 26
            ']' -> 27
            '\\' -> 43
            ';' -> 39
            '\'' -> 40
            ',' -> 51
            '.' -> 52
            '/' -> 53
            else -> {
                // For special characters, use input text command as fallback
                Log.w(TAG, "Unknown character: $char, using input text fallback")
                executeRootCommand("input text \"$char\"")
                0
            }
        }
    }
    
    /**
     * Attempts to enable USB HID Gadget mode
     * Returns true if successful or already enabled
     */
    private fun enableUsbHidGadget(): Boolean {
        return try {
            Log.d(TAG, "=== Attempting to enable USB HID Gadget ===")
            
            // Step 0: Try to mount ConfigFS (Android 10+ often has it but not mounted)
            Log.d(TAG, "Checking if ConfigFS is mounted...")
            val configfsMounted = executeRootCommand("mount | grep -q 'configfs on /sys/kernel/config'")
            if (!configfsMounted) {
                Log.d(TAG, "ConfigFS not mounted, attempting to mount it...")
                val mountResult = executeRootCommand("mount -t configfs none /sys/kernel/config")
                if (mountResult) {
                    Log.d(TAG, "✓ ConfigFS mounted successfully!")
                    Thread.sleep(500) // Give it a moment to initialize
                } else {
                    Log.w(TAG, "⚠ Failed to mount ConfigFS - may need custom kernel")
                }
            } else {
                Log.d(TAG, "✓ ConfigFS already mounted")
            }
            
            // Step 1: Check if USB Device Controller (UDC) exists
            val udcProcess = Runtime.getRuntime().exec(arrayOf("su", "-c", "ls /sys/class/udc/ 2>/dev/null"))
            val udcReader = BufferedReader(InputStreamReader(udcProcess.inputStream))
            val udcDevices = udcReader.readLines().filter { it.isNotBlank() }
            udcReader.close()
            udcProcess.waitFor()
            
            if (udcDevices.isEmpty()) {
                Log.w(TAG, "⚠ No USB Device Controller found - USB gadget hardware not available")
                return false
            }
            
            val udc = udcDevices.first()
            Log.d(TAG, "Found UDC: $udc")
            
            // Step 2: Try Android USB interface first (simpler method)
            val androidUsbPath = "/sys/class/android_usb/android0"
            val androidUsbExists = executeRootCommand("test -d $androidUsbPath")
            
            if (androidUsbExists) {
                Log.d(TAG, "Found Android USB interface, trying to enable HID...")
                
                // Try multiple methods to write to protected sysfs files
                
                // Method 1: Try direct echo (may fail due to permissions)
                var disableResult = executeRootCommand("echo 0 > $androidUsbPath/enable")
                if (!disableResult) {
                    // Method 2: Try with chmod first
                    Log.d(TAG, "Direct write failed, trying chmod method...")
                    executeRootCommand("chmod 666 $androidUsbPath/enable 2>/dev/null")
                    disableResult = executeRootCommand("echo 0 > $androidUsbPath/enable")
                }
                if (!disableResult) {
                    // Method 3: Try using sh -c with explicit shell
                    Log.d(TAG, "Trying explicit shell method...")
                    disableResult = executeRootCommand("sh -c 'echo 0 > $androidUsbPath/enable'")
                }
                Log.d(TAG, "Disable result: $disableResult")
                Thread.sleep(500)
                
                // Set function to hid - try multiple methods
                var setFunctionResult = executeRootCommand("echo hid > $androidUsbPath/functions")
                if (!setFunctionResult) {
                    executeRootCommand("chmod 666 $androidUsbPath/functions 2>/dev/null")
                    setFunctionResult = executeRootCommand("echo hid > $androidUsbPath/functions")
                }
                if (!setFunctionResult) {
                    setFunctionResult = executeRootCommand("sh -c 'echo hid > $androidUsbPath/functions'")
                }
                Log.d(TAG, "Set function result: $setFunctionResult")
                
                // Check what function was set
                try {
                    val funcCheck = Runtime.getRuntime().exec(arrayOf("su", "-c", "cat $androidUsbPath/functions 2>/dev/null"))
                    val funcReader = BufferedReader(InputStreamReader(funcCheck.inputStream))
                    val currentFunc = funcReader.readLine()?.trim()
                    funcReader.close()
                    funcCheck.waitFor()
                    Log.d(TAG, "Current USB function: $currentFunc")
                    if (currentFunc?.contains("hid") == true) {
                        Log.d(TAG, "✓ USB function set to HID!")
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Could not read USB function: ${e.message}")
                }
                
                Thread.sleep(500)
                
                // Enable - try multiple methods
                var enableResult = executeRootCommand("echo 1 > $androidUsbPath/enable")
                if (!enableResult) {
                    executeRootCommand("chmod 666 $androidUsbPath/enable 2>/dev/null")
                    enableResult = executeRootCommand("echo 1 > $androidUsbPath/enable")
                }
                if (!enableResult) {
                    enableResult = executeRootCommand("sh -c 'echo 1 > $androidUsbPath/enable'")
                }
                Log.d(TAG, "Enable result: $enableResult")
                
                // Verify it's enabled
                try {
                    val enabledCheck = Runtime.getRuntime().exec(arrayOf("su", "-c", "cat $androidUsbPath/enable 2>/dev/null"))
                    val enabledReader = BufferedReader(InputStreamReader(enabledCheck.inputStream))
                    val enabled = enabledReader.readLine()?.trim()
                    enabledReader.close()
                    enabledCheck.waitFor()
                    Log.d(TAG, "USB enabled status: $enabled")
                } catch (e: Exception) {
                    Log.w(TAG, "Could not read USB enable status: ${e.message}")
                }
                
                // Check if we can use setprop as alternative
                if (!enableResult || !setFunctionResult) {
                    Log.w(TAG, "Sysfs write failed, trying setprop method...")
                    // Some Android versions use properties
                    executeRootCommand("setprop sys.usb.config hid")
                    executeRootCommand("setprop sys.usb.configfs 1")
                    Thread.sleep(1000)
                }
                
                if (enableResult && setFunctionResult) {
                    Log.d(TAG, "✓ USB HID enabled via Android USB interface")
                    Log.d(TAG, "Waiting for device to be created...")
                    Thread.sleep(2000)
                    return true
                } else {
                    Log.w(TAG, "Failed to enable via Android USB interface (permission denied), trying configfs...")
                }
            } else {
                Log.d(TAG, "Android USB interface not found at $androidUsbPath, trying configfs...")
            }
            
            // Step 3: Check if configfs is available (after mounting attempt)
            val configfsExists = executeRootCommand("test -d /sys/kernel/config/usb_gadget")
            if (!configfsExists) {
                Log.w(TAG, "⚠ ConfigFS not available even after mounting attempt")
                Log.w(TAG, "⚠ This means kernel doesn't have ConfigFS compiled in")
                Log.w(TAG, "⚠ You need a custom kernel with CONFIG_CONFIGFS_FS=y")
                return false
            } else {
                Log.d(TAG, "✓ ConfigFS is available - USB gadget can be configured!")
            }
            
            // Step 4: Create USB gadget configuration
            val gadgetName = "g1"
            val gadgetPath = "/sys/kernel/config/usb_gadget/$gadgetName"
            
            // Check if already exists
            val exists = executeRootCommand("test -d $gadgetPath")
            if (exists) {
                Log.d(TAG, "USB gadget already exists: $gadgetName")
            } else {
                Log.d(TAG, "Creating USB gadget: $gadgetName")
                
                // Create gadget directory
                if (!executeRootCommand("mkdir -p $gadgetPath")) {
                    Log.e(TAG, "Failed to create gadget directory")
                    return false
                }
                
                // Set vendor and product IDs (generic USB keyboard)
                executeRootCommand("echo 0x1d6b > $gadgetPath/idVendor")
                executeRootCommand("echo 0x0104 > $gadgetPath/idProduct")
                
                // Set device strings
                executeRootCommand("mkdir -p $gadgetPath/strings/0x409")
                executeRootCommand("echo \"BadUSB\" > $gadgetPath/strings/0x409/manufacturer")
                executeRootCommand("echo \"HID Keyboard\" > $gadgetPath/strings/0x409/product")
                executeRootCommand("echo \"1\" > $gadgetPath/strings/0x409/serialnumber")
                
                // Create HID function
                val functionPath = "$gadgetPath/functions/hid.usb0"
                if (!executeRootCommand("mkdir -p $functionPath")) {
                    Log.e(TAG, "Failed to create HID function directory")
                    return false
                }
                
                // Set HID report descriptor (simple keyboard - 8 bytes)
                // This is a minimal keyboard HID descriptor
                val hidDescriptor = "05010906a1018501050719e029e7750195087501810295017508810195057501050819012905910295017503910195067508150026ff00050719002aff008100c0"
                
                // Write descriptor using echo and xxd (if available) or direct hex
                val descSuccess = executeRootCommand("echo -n \"$hidDescriptor\" | xxd -r -p > $functionPath/report_desc 2>/dev/null || echo \"05010906a1018501050719e029e7750195087501810295017508810195057501050819012905910295017503910195067508150026ff00050719002aff008100c0\" | xxd -r -p > $functionPath/report_desc")
                
                if (!descSuccess) {
                    // Fallback: try writing descriptor directly as binary
                    Log.w(TAG, "xxd not available, trying alternative method...")
                    // For now, just set the report length - descriptor might need manual setup
                }
                
                // Set protocol, subclass, report length
                executeRootCommand("echo 1 > $functionPath/protocol")
                executeRootCommand("echo 1 > $functionPath/subclass")
                executeRootCommand("echo 8 > $functionPath/report_length")
                
                // Link function to configuration
                executeRootCommand("mkdir -p $gadgetPath/configs/c.1")
                executeRootCommand("mkdir -p $gadgetPath/configs/c.1/strings/0x409")
                executeRootCommand("echo \"HID Keyboard\" > $gadgetPath/configs/c.1/strings/0x409/configuration")
                executeRootCommand("ln -sf $functionPath $gadgetPath/configs/c.1/hid.usb0")
                
                Log.d(TAG, "USB gadget configuration created")
            }
            
            // Step 5: Bind to UDC
            val udcPath = "$gadgetPath/UDC"
            val currentUdc = try {
                val udcCheck = Runtime.getRuntime().exec(arrayOf("su", "-c", "cat $udcPath 2>/dev/null"))
                val udcCheckReader = BufferedReader(InputStreamReader(udcCheck.inputStream))
                val current = udcCheckReader.readLine()?.trim()
                udcCheckReader.close()
                udcCheck.waitFor()
                current
            } catch (e: Exception) {
                null
            }
            
            if (currentUdc == udc) {
                Log.d(TAG, "USB gadget already bound to UDC: $udc")
                return true
            }
            
            Log.d(TAG, "Binding USB gadget to UDC: $udc")
            val bindSuccess = executeRootCommand("echo $udc > $udcPath")
            
            if (bindSuccess) {
                Log.d(TAG, "✓ USB HID Gadget enabled successfully!")
                return true
            } else {
                Log.e(TAG, "❌ Failed to bind USB gadget to UDC")
                return false
            }
            
        } catch (e: Exception) {
            Log.e(TAG, "Error enabling USB HID gadget: ${e.message}", e)
            return false
        }
    }
    
    private fun executeRootCommand(command: String): Boolean {
        return executeRootCommandWithTimeout(command, 2000)
    }
    
    private fun executeRootCommandWithTimeout(command: String, timeoutMs: Long): Boolean {
        return try {
            logToFile("=== Requesting root for: $command ===")
            
            // CRITICAL: Try multiple methods - LineageOS 22.2 / Magisk may need specific approach
            Log.e(TAG, "🔴 REQUESTING ROOT PERMISSION - You should see a prompt!")
            logToFile("🔴 REQUESTING ROOT PERMISSION")
            
            // Method 1: Try su -c first (some systems prefer this)
            logToFile("Trying Method 1: su -c '$command'")
            try {
                val process1 = Runtime.getRuntime().exec(arrayOf("su", "-c", command))
                val outputReader1 = BufferedReader(InputStreamReader(process1.inputStream))
                val errorReader1 = BufferedReader(InputStreamReader(process1.errorStream))
                
                val finished1 = process1.waitFor(timeoutMs + 15000, TimeUnit.MILLISECONDS)
                
                if (finished1) {
                    val output1 = outputReader1.readLines()
                    val errors1 = errorReader1.readLines()
                    val exitCode1 = process1.exitValue()
                    outputReader1.close()
                    errorReader1.close()
                    
                    val errorText1 = errors1.joinToString(" ")
                    logToFile("Method 1 result: exit=$exitCode1, errors='$errorText1'")
                    
                    if (exitCode1 == 0 && !errorText1.contains("Permission denied") && !errorText1.contains("not allowed")) {
                        logToFile("✓ Root command succeeded via su -c")
                        return true
                    } else if (errorText1.contains("Permission denied") || errorText1.contains("not allowed")) {
                        logToFile("❌ Method 1: Permission denied - $errorText1")
                    }
                } else {
                    process1.destroyForcibly()
                    outputReader1.close()
                    errorReader1.close()
                    logToFile("Method 1: Timed out")
                }
            } catch (e: Exception) {
                logToFile("Method 1 failed: ${e.message}")
            }
            
            // Method 2: Interactive su shell (triggers permission prompt)
            logToFile("Trying Method 2: Interactive su shell")
            val process = Runtime.getRuntime().exec("su")
            val os = DataOutputStream(process.outputStream)
            val outputReader = BufferedReader(InputStreamReader(process.inputStream))
            val errorReader = BufferedReader(InputStreamReader(process.errorStream))
            
            // Write command and exit
            os.writeBytes("$command\n")
            os.writeBytes("echo EXIT_CODE:\$?\n") // Get exit code
            os.writeBytes("exit\n")
            os.flush()
            
            // Wait longer for permission prompt (user needs time to grant)
            val finished = process.waitFor(timeoutMs + 15000, TimeUnit.MILLISECONDS) // Extra 15 seconds for prompt
            
            if (!finished) {
                logToFile("❌ Method 2: Root command timed out - permission may not have been granted")
                Log.e(TAG, "❌ Root command timed out - did you grant permission?")
                logToFile("Troubleshooting:")
                logToFile("  1. Open Magisk app")
                logToFile("  2. Go to Superuser tab")
                logToFile("  3. Find 'BadUSB HID Keyboard' (com.badusb.hidkeyboard)")
                logToFile("  4. Make sure it's set to 'Grant' (not 'Deny')")
                logToFile("  5. If it's not listed, run the app again and grant when prompted")
                logToFile("  6. Check Magisk Settings → Superuser → Automatic response → 'Grant'")
                process.destroyForcibly()
                outputReader.close()
                errorReader.close()
                os.close()
                return false
            }
            
            // Read output
            val output = outputReader.readLines()
            val errors = errorReader.readLines()
            outputReader.close()
            errorReader.close()
            os.close()
            
            val exitCode = process.exitValue()
            val errorText = errors.joinToString(" ")
            logToFile("Method 2 result: exit=$exitCode, errors='$errorText', output='${output.joinToString(" ")}'")
            
            // Check for permission denied
            if (errorText.contains("Permission denied") || errorText.contains("not allowed")) {
                logToFile("❌ Root permission denied: $errorText")
                Log.e(TAG, "❌ Root permission denied! Grant root access in Magisk")
                Log.e(TAG, "Error: $errorText")
                logToFile("=== TROUBLESHOOTING ROOT ACCESS ===")
                logToFile("SELinux is Permissive ✓")
                logToFile("But root is still denied - this means Magisk is blocking it")
                logToFile("")
                logToFile("SOLUTION:")
                logToFile("1. Open Magisk app")
                logToFile("2. Go to 'Superuser' tab (shield icon)")
                logToFile("3. Find 'BadUSB HID Keyboard' app")
                logToFile("4. Tap it and set to 'Grant' (not 'Deny' or 'Prompt')")
                logToFile("5. Or delete the entry and run app again to get fresh prompt")
                logToFile("6. In Magisk Settings → Superuser:")
                logToFile("   - Set 'Automatic response' to 'Grant' (for testing)")
                logToFile("   - Make sure 'Superuser' toggle is ON")
                return false
            }
            
            // Check exit code from output
            val exitCodeFromOutput = output.find { it.startsWith("EXIT_CODE:") }?.substringAfter("EXIT_CODE:")?.toIntOrNull()
            val finalExitCode = exitCodeFromOutput ?: exitCode
            
            if (finalExitCode == 0) {
                logToFile("✓ Root command succeeded: $command")
                return true
            } else {
                logToFile("✗ Root command failed with exit code $finalExitCode: $command")
                logToFile("Errors: $errorText")
                return false
            }
        } catch (e: Exception) {
            val errorMsg = "Error executing root command '$command': ${e.message}"
            Log.e(TAG, errorMsg, e)
            logToFile("$errorMsg\n${e.stackTraceToString()}")
            false
        }
    }
    
    /**
     * Verifies that the USB gadget is actually connected to a host (PC),
     * not just that the device file exists (which can happen when cable is plugged into phone first)
     * REQUIRES UDC binding check to pass - this is the most reliable indicator
     */
    private fun verifyUsbGadgetConnected(): Boolean {
        return try {
            var udcBindingPassed = false
            var writeTestPassed = false
            
            // METHOD 1 (REQUIRED): Check if USB gadget is bound to a UDC (USB Device Controller)
            // This is the MOST RELIABLE indicator - if gadget is bound to UDC, it's connected to host
            try {
                val gadgetCheck = Runtime.getRuntime().exec(arrayOf("su", "-c", "ls /sys/kernel/config/usb_gadget/ 2>/dev/null"))
                val gadgetReader = BufferedReader(InputStreamReader(gadgetCheck.inputStream))
                val gadgets = gadgetReader.readLines().filter { it.isNotBlank() }
                gadgetReader.close()
                gadgetCheck.waitFor()
                
                if (gadgets.isNotEmpty()) {
                    // Check each gadget to see if it's bound to a UDC
                    for (gadget in gadgets) {
                        val udcPath = "/sys/kernel/config/usb_gadget/$gadget/UDC"
                        val udcContent = try {
                            val udcProcess = Runtime.getRuntime().exec(arrayOf("su", "-c", "cat $udcPath 2>/dev/null"))
                            val udcReader = BufferedReader(InputStreamReader(udcProcess.inputStream))
                            val content = udcReader.readLine()?.trim()
                            udcReader.close()
                            udcProcess.waitFor()
                            content
                        } catch (e: Exception) {
                            null
                        }
                        
                        // CRITICAL: UDC must have content and NOT be "(none)" to be connected
                        if (!udcContent.isNullOrEmpty() && udcContent != "(none)" && udcContent.isNotBlank()) {
                            Log.d(TAG, "✓ UDC Check: USB gadget '$gadget' is bound to UDC '$udcContent' - CONNECTED TO PC")
                            logToFile("✓ UDC Check: USB gadget '$gadget' is bound to UDC '$udcContent' - CONNECTED TO PC")
                            udcBindingPassed = true
                            break
                        } else {
                            Log.w(TAG, "✗ UDC Check: USB gadget '$gadget' UDC is '$udcContent' - NOT connected to PC")
                            logToFile("✗ UDC Check: USB gadget '$gadget' UDC is '$udcContent' - NOT connected to PC")
                        }
                    }
                } else {
                    Log.w(TAG, "✗ UDC Check: No USB gadgets found in /sys/kernel/config/usb_gadget/")
                    logToFile("✗ UDC Check: No USB gadgets found")
                }
            } catch (e: Exception) {
                Log.w(TAG, "✗ UDC Check failed: ${e.message}")
                logToFile("✗ UDC Check failed: ${e.message}")
            }
            
            // METHOD 2 (VERIFICATION): Try to write to the device as additional check
            // This helps confirm the device is actually functional and connected
            val device = hidg0Device
            if (device != null && device.exists()) {
                if (verifyDeviceWritable(device)) {
                    Log.d(TAG, "✓ Write Test: Device is writable")
                    logToFile("✓ Write Test: Device is writable")
                    writeTestPassed = true
                } else {
                    Log.w(TAG, "✗ Write Test: Device exists but NOT writable")
                    logToFile("✗ Write Test: Device exists but NOT writable")
                }
            }
            
            // REQUIREMENT: UDC binding MUST pass (this is the definitive check)
            // Write test is just for additional verification
            if (udcBindingPassed) {
                if (writeTestPassed) {
                    Log.d(TAG, "✓✓✓ PC connection VERIFIED: UDC bound + device writable")
                    logToFile("✓✓✓ PC connection VERIFIED: UDC bound + device writable")
                } else {
                    Log.d(TAG, "✓✓✓ PC connection VERIFIED: UDC bound (write test unclear)")
                    logToFile("✓✓✓ PC connection VERIFIED: UDC bound (write test unclear)")
                }
                return true
            } else {
                Log.w(TAG, "✗✗✗ PC connection FAILED: UDC NOT bound - device NOT connected to PC")
                logToFile("✗✗✗ PC connection FAILED: UDC NOT bound - device NOT connected to PC")
                logToFile("⚠ Please connect the USB cable to the PC (not just phone)")
                return false
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error during USB verification: ${e.message}")
            logToFile("Error during USB verification: ${e.message}")
            // If verification completely fails, be conservative and return false
            return false
        }
    }
    
    /**
     * Verifies that a specific device file is writable (indicates connection)
     */
    private fun verifyDeviceWritable(device: File): Boolean {
        return try {
            val testStream = FileOutputStream(device)
            val testReport = byteArrayOf(0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00)
            testStream.write(testReport)
            testStream.flush()
            testStream.close()
            true
        } catch (e: Exception) {
            false
        }
    }
}
