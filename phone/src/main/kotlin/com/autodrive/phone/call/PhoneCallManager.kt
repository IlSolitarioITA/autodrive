package com.autodrive.phone.call

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.ContactsContract
import android.telecom.TelecomManager
import android.telephony.PhoneStateListener
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import com.autodrive.phone.audio.PhoneTtsManager
import com.autodrive.phone.diagnostics.DiagnosticLogger
import com.autodrive.phone.network.DualNetworkConnector
import com.autodrive.phone.network.WsClientStatus
import com.autodrive.protocol.AutoMessage
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.text.Normalizer
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

data class ContactPhoneMatch(
    val name: String,
    val number: String,
)

/**
 * Monitors incoming phone calls on `:phone` (`TelephonyCallback` on API 31+, `PhoneStateListener`
 * fallback + `ACTION_PHONE_STATE_CHANGED` for caller number resolution via `ContactsContract`)
 * and executes `ANSWER` / `REJECT` commands from `:headunit` via `TelecomManager`.
 */
class PhoneCallManager(
    context: Context,
    private val connector: DualNetworkConnector,
    private val ttsManager: PhoneTtsManager,
) {
    private val appContext = context.applicationContext
    private val telephonyManager = appContext.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
    private val telecomManager = appContext.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager
    private val exceptionHandler = CoroutineExceptionHandler { _, _ -> }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + exceptionHandler)

    @Volatile
    private var listenerRegistered: Boolean = false

    @Volatile
    private var lastCallState: String = STATE_IDLE

    @Volatile
    private var lastCallerNumber: String? = null

    @Volatile
    private var lastCallerName: String = DEFAULT_CALLER_LABEL

    private var telephonyCallback: Any? = null

    @Suppress("DEPRECATION")
    private var legacyPhoneStateListener: PhoneStateListener? = null

    private val phoneStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != TelephonyManager.ACTION_PHONE_STATE_CHANGED) return
            val stateStr = intent.getStringExtra(TelephonyManager.EXTRA_STATE) ?: return
            @Suppress("DEPRECATION")
            val incomingNumber = intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER)
                ?.trim()
                ?.takeIf { it.isNotEmpty() }

            if (!incomingNumber.isNullOrBlank()) {
                lastCallerNumber = incomingNumber
                lastCallerName = resolveContactName(incomingNumber) ?: incomingNumber
            }

            val mappedState = when (stateStr) {
                TelephonyManager.EXTRA_STATE_RINGING -> STATE_RINGING
                TelephonyManager.EXTRA_STATE_OFFHOOK -> STATE_OFFHOOK
                else -> STATE_IDLE
            }
            onCallStateChanged(mappedState)
        }
    }

    init {
        registerPhoneStateBroadcastReceiver()
        refreshListenerIfPermitted()

        scope.launch {
            connector.incomingMessages
                .filterIsInstance<AutoMessage.CallControlAction>()
                .collect { action ->
                    handleCallControlAction(action.action)
                }
        }

        scope.launch {
            connector.incomingMessages
                .filterIsInstance<AutoMessage.VoiceCallContact>()
                .collect { req ->
                    handleVoiceCallContact(req.contactName)
                }
        }

        scope.launch {
            connector.state
                .map { it.wsStatus == WsClientStatus.CONNECTED }
                .distinctUntilChanged()
                .collect { connected ->
                    if (connected && lastCallState == STATE_RINGING) {
                        sendCurrentCallState()
                    }
                }
        }
    }

    fun refreshListenerIfPermitted() {
        if (listenerRegistered) return
        if (!hasReadPhoneStatePermission()) return
        val tm = telephonyManager ?: return

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                registerApi31Callback(tm)
            } else {
                registerLegacyListener(tm)
            }
            listenerRegistered = true
        } catch (se: SecurityException) {
            DiagnosticLogger.logError("CALL", "Permesso READ_PHONE_STATE mancante", se)
        } catch (t: Throwable) {
            DiagnosticLogger.logError("CALL", "Errore registrazione TelephonyCallback", t)
        }
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun registerApi31Callback(tm: TelephonyManager) {
        val cb = object : TelephonyCallback(), TelephonyCallback.CallStateListener {
            override fun onCallStateChanged(state: Int) {
                val mapped = when (state) {
                    TelephonyManager.CALL_STATE_RINGING -> STATE_RINGING
                    TelephonyManager.CALL_STATE_OFFHOOK -> STATE_OFFHOOK
                    else -> STATE_IDLE
                }
                onCallStateChanged(mapped)
            }
        }
        telephonyCallback = cb
        tm.registerTelephonyCallback(appContext.mainExecutor, cb)
    }

    @Suppress("DEPRECATION")
    private fun registerLegacyListener(tm: TelephonyManager) {
        val listener = object : PhoneStateListener() {
            override fun onCallStateChanged(state: Int, phoneNumber: String?) {
                if (!phoneNumber.isNullOrBlank()) {
                    lastCallerNumber = phoneNumber.trim()
                    lastCallerName = resolveContactName(phoneNumber.trim()) ?: phoneNumber.trim()
                }
                val mapped = when (state) {
                    TelephonyManager.CALL_STATE_RINGING -> STATE_RINGING
                    TelephonyManager.CALL_STATE_OFFHOOK -> STATE_OFFHOOK
                    else -> STATE_IDLE
                }
                onCallStateChanged(mapped)
            }
        }
        legacyPhoneStateListener = listener
        tm.listen(listener, PhoneStateListener.LISTEN_CALL_STATE)
    }

    private fun registerPhoneStateBroadcastReceiver() {
        runCatching {
            val filter = IntentFilter(TelephonyManager.ACTION_PHONE_STATE_CHANGED)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appContext.registerReceiver(phoneStateReceiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                appContext.registerReceiver(phoneStateReceiver, filter)
            }
        }
    }

    private fun onCallStateChanged(newState: String) {
        if (newState == STATE_IDLE) {
            lastCallerNumber = null
            lastCallerName = DEFAULT_CALLER_LABEL
        }
        val changed = newState != lastCallState
        lastCallState = newState
        if (changed || newState == STATE_RINGING) {
            sendCurrentCallState()
        }
    }

    private fun sendCurrentCallState() {
        val stateToSend = lastCallState
        val nameToSend = if (stateToSend == STATE_IDLE) "" else lastCallerName
        val numberToSend = if (stateToSend == STATE_IDLE) null else lastCallerNumber
        scope.launch {
            connector.send(
                AutoMessage.IncomingCallState(
                    state = stateToSend,
                    callerName = nameToSend,
                    callerNumber = numberToSend,
                ),
            )
        }
    }

    @SuppressLint("MissingPermission")
    private fun handleCallControlAction(action: String) {
        val tm = telecomManager ?: return
        when (action.uppercase()) {
            ACTION_ANSWER -> {
                try {
                    @Suppress("DEPRECATION")
                    tm.acceptRingingCall()
                } catch (se: SecurityException) {
                    DiagnosticLogger.logError("CALL", "Permesso ANSWER_PHONE_CALLS non concesso per rispondere", se)
                } catch (t: Throwable) {
                    DiagnosticLogger.logError("CALL", "Errore acceptRingingCall", t)
                }
            }

            ACTION_REJECT -> {
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        @Suppress("DEPRECATION")
                        tm.endCall()
                    }
                } catch (se: SecurityException) {
                    DiagnosticLogger.logError("CALL", "Permesso ANSWER_PHONE_CALLS non concesso per rifiutare", se)
                } catch (t: Throwable) {
                    DiagnosticLogger.logError("CALL", "Errore endCall", t)
                }
            }
        }
    }

    private fun resolveContactName(phoneNumber: String): String? {
        if (ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.READ_CONTACTS,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            return null
        }
        return runCatching {
            val lookupUri = Uri.withAppendedPath(
                ContactsContract.PhoneLookup.CONTENT_FILTER_URI,
                Uri.encode(phoneNumber),
            )
            appContext.contentResolver.query(
                lookupUri,
                arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    cursor.getString(0)?.trim()?.takeIf { it.isNotBlank() }
                } else {
                    null
                }
            }
        }.getOrNull()
    }

    @SuppressLint("MissingPermission")
    private fun handleVoiceCallContact(rawContactName: String) {
        val query = rawContactName.trim()
        if (query.isEmpty()) return

        if (ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.READ_CONTACTS,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            ttsManager.speak("Permesso rubrica non concesso sul telefono", priority = true)
            return
        }
        if (ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.CALL_PHONE,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            ttsManager.speak("Permesso chiamate non concesso sul telefono", priority = true)
            return
        }

        val match = findBestContact(query)
        if (match == null) {
            ttsManager.speak("Contatto $query non trovato in rubrica", priority = true)
            return
        }

        ttsManager.speak("Chiamo ${match.name}", priority = true)
        scope.launch {
            delay(900L)
            placeOutgoingCall(match.number)
        }
    }

    @SuppressLint("MissingPermission")
    private fun placeOutgoingCall(phoneNumber: String) {
        val cleanNum = phoneNumber.trim()
        val telUri = Uri.parse("tel:${Uri.encode(cleanNum)}")
        val intentLaunched = runCatching {
            val callIntent = Intent(Intent.ACTION_CALL, telUri).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            appContext.startActivity(callIntent)
            true
        }.getOrDefault(false)

        if (!intentLaunched) {
            try {
                telecomManager?.placeCall(telUri, android.os.Bundle())
            } catch (se: SecurityException) {
                DiagnosticLogger.logError("CALL", "Permesso CALL_PHONE negato", se)
                ttsManager.speak("Permesso chiamate negato", priority = true)
            } catch (t: Throwable) {
                DiagnosticLogger.logError("CALL", "Errore avvio chiamata vocale", t)
            }
        }
    }

    fun findBestContact(queryName: String): ContactPhoneMatch? {
        if (ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.READ_CONTACTS,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            return null
        }

        val normQuery = normalizeForFuzzy(queryName)
        if (normQuery.isBlank()) return null

        var bestMatch: ContactPhoneMatch? = null
        var bestScore = 0.0

        runCatching {
            appContext.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                    ContactsContract.CommonDataKinds.Phone.NUMBER,
                ),
                null,
                null,
                null,
            )?.use { cursor ->
                val nameIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val numIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                if (nameIdx < 0 || numIdx < 0) return@use

                while (cursor.moveToNext()) {
                    val displayName = cursor.getString(nameIdx)?.trim().orEmpty()
                    val number = cursor.getString(numIdx)?.trim().orEmpty()
                    if (displayName.isBlank() || number.isBlank()) continue

                    val score = fuzzyNameScore(normQuery, displayName)
                    if (score > bestScore) {
                        bestScore = score
                        bestMatch = ContactPhoneMatch(name = displayName, number = number)
                    }
                }
            }
        }

        return if (bestScore >= FUZZY_MATCH_THRESHOLD) bestMatch else null
    }

    private fun fuzzyNameScore(normQuery: String, candidateDisplayName: String): Double {
        val normCand = normalizeForFuzzy(candidateDisplayName)
        if (normCand.isBlank()) return 0.0
        if (normCand == normQuery) return 1.0
        if (normCand.contains(normQuery)) {
            val ratio = normQuery.length.toDouble() / normCand.length.toDouble()
            return 0.85 + 0.14 * ratio
        }
        if (normQuery.contains(normCand) && normCand.length >= 3) {
            return 0.82
        }

        var best = levenshteinSimilarity(normQuery, normCand)
        val candTokens = normCand.split(" ").filter { it.isNotBlank() }
        for (token in candTokens) {
            val sim = levenshteinSimilarity(normQuery, token)
            if (sim > best) best = sim
        }
        return best
    }

    private fun normalizeForFuzzy(input: String): String {
        val lower = input.lowercase(Locale.ITALIAN)
        val decomposed = Normalizer.normalize(lower, Normalizer.Form.NFD)
        return decomposed
            .replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
            .replace(Regex("[^a-z0-9\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun levenshteinSimilarity(a: String, b: String): Double {
        if (a == b) return 1.0
        val maxLen = max(a.length, b.length)
        if (maxLen == 0) return 1.0
        val prev = IntArray(b.length + 1) { it }
        val curr = IntArray(b.length + 1)
        for (i in 1..a.length) {
            curr[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                curr[j] = min(min(curr[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost)
            }
            System.arraycopy(curr, 0, prev, 0, b.length + 1)
        }
        return 1.0 - (prev[b.length].toDouble() / maxLen.toDouble())
    }

    private fun hasReadPhoneStatePermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.READ_PHONE_STATE,
        ) == PackageManager.PERMISSION_GRANTED
    }

    companion object {
        const val STATE_RINGING = "RINGING"
        const val STATE_OFFHOOK = "OFFHOOK"
        const val STATE_IDLE = "IDLE"
        const val ACTION_ANSWER = "ANSWER"
        const val ACTION_REJECT = "REJECT"
        private const val DEFAULT_CALLER_LABEL = "Chiamata in arrivo"
        private const val FUZZY_MATCH_THRESHOLD = 0.75
    }
}
