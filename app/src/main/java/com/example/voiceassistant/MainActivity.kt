package com.example.voiceassistant

import android.Manifest
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.MotionEvent
import android.widget.ImageButton
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import kotlinx.serialization.InternalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.encodeToString // Required for json.encodeToString
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

// Data class for the Uplift AI TTS request payload
@OptIn(InternalSerializationApi::class) // Opt-in for the data class itself
@Serializable
data class UpliftTtsRequest(val voiceId: String, val text: String, val outputFormat: String)

@OptIn(InternalSerializationApi::class) // MainActivity also uses it
class MainActivity : AppCompatActivity() {

    // --- API KEYS ---
    private val geminiApiKey = "AIzaSyCUzEg6PFuBcN3_Pvrz-FzTpypI8YCySzU"
    private val upliftApiKey = "sk_api_22f0aa94a56e8f3129e9ba5a5a4959bad2869130910e246f8646ff335bf72a0c"
    // --------------------------------

    private lateinit var micButton: ImageButton
    private lateinit var statusTextView: TextView
    private var mediaRecorder: MediaRecorder? = null
    private var audioFile: File? = null
    private var ttsMediaPlayer: MediaPlayer? = null

    private val client = OkHttpClient()
    private val json = Json { ignoreUnknownKeys = true }

    private val permissionRequestCode = 101

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        micButton = findViewById(R.id.micButton)
        statusTextView = findViewById(R.id.statusTextView)
        statusTextView.text = getString(R.string.status_press_and_hold)

        setupMicButton()
    }

    private fun setupMicButton() {
        micButton.setOnTouchListener { view, motionEvent ->
            when (motionEvent.action) {
                MotionEvent.ACTION_DOWN -> {
                    if (hasPermissions()) {
                        startRecording()
                    } else {
                        requestPermissions()
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    stopRecording()
                    view.performClick()
                    true
                }
                else -> false
            }
        }
    }

    private fun startRecording() {
        audioFile = File(externalCacheDir, "recording.mp4")
        mediaRecorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            MediaRecorder(this@MainActivity)
        } else {
            @Suppress("DEPRECATION")
            MediaRecorder()
        }.apply {
            try {
                setAudioSource(MediaRecorder.AudioSource.MIC)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setOutputFile(audioFile?.absolutePath)
                prepare()
                start()
                runOnUiThread { statusTextView.text = getString(R.string.status_listening) }
            } catch (e: IOException) {
                Log.e("MainActivity", "MediaRecorder prepare() or start() failed", e)
                runOnUiThread { statusTextView.text = getString(R.string.error_recording_setup_failed) }
                releaseMediaRecorder()
            } catch (e: IllegalStateException) {
                Log.e("MainActivity", "MediaRecorder start() failed - IllegalStateException", e)
                runOnUiThread { statusTextView.text = getString(R.string.error_recording_start_failed) }
                releaseMediaRecorder()
            }
        }
    }

    private fun releaseMediaRecorder() {
        mediaRecorder?.let {
            try {
                if (audioFile?.exists() == true) {
                    it.stop()
                }
            } catch (e: IllegalStateException) {
                Log.w("MainActivity", "MediaRecorder.stop() failed during release: ${e.message}")
            }
            try {
                it.reset()
            } catch (e: IllegalStateException) {
                Log.w("MainActivity", "MediaRecorder.reset() failed during release: ${e.message}")
            }
            it.release()
        }
        mediaRecorder = null
        audioFile?.delete()
        audioFile = null
    }

    private fun stopRecording() {
        if (mediaRecorder == null) {
            if (audioFile == null || audioFile?.exists() == false || audioFile?.length() == 0L) {
                runOnUiThread { statusTextView.text = getString(R.string.status_press_and_hold) }
                audioFile?.delete()
                audioFile = null
            }
            return
        }

        try {
            mediaRecorder?.stop()
        } catch (e: IllegalStateException) {
            Log.e("MainActivity", "MediaRecorder.stop() failed: ", e)
            audioFile?.delete()
            audioFile = null
            runOnUiThread { statusTextView.text = "Recording error" } // Hardcoded string
            releaseMediaRecorder()
            return
        } catch (e: RuntimeException) {
            Log.e("MainActivity", "MediaRecorder.stop() failed with RuntimeException: ", e)
            audioFile?.delete()
            audioFile = null
            runOnUiThread { statusTextView.text = "Recording error" } // Hardcoded string
            releaseMediaRecorder()
            return
        }

        val recordedFile = audioFile
        if (recordedFile != null && recordedFile.exists() && recordedFile.length() > 0) {
            runOnUiThread { statusTextView.text = getString(R.string.status_processing) }
            transcribeAudio(recordedFile) // Groq STT is still used
        } else {
            Log.w("MainActivity", "Audio file does not exist or is empty after stopRecording.")
            runOnUiThread {
                statusTextView.text = when {
                    recordedFile == null -> getString(R.string.status_no_audio_recorded)
                    !recordedFile.exists() -> getString(R.string.status_no_audio_recorded)
                    else -> getString(R.string.status_recording_too_short)
                }
            }
            recordedFile?.delete()
        }
        mediaRecorder?.release()
        mediaRecorder = null
        audioFile = null
    }

    // Using Groq for Speech-to-Text (Transcription)
    private fun transcribeAudio(file: File) {
        val groqSttApiKey = "" // Assuming you still want to use Groq for STT
        val requestBody = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("file", file.name, file.asRequestBody("audio/mp4".toMediaType()))
            .addFormDataPart("model", "whisper-large-v3")
            .build()

        val request = Request.Builder()
            .url("https://api.groq.com/openai/v1/audio/transcriptions")
            .header("Authorization", "Bearer $groqSttApiKey")
            .post(requestBody)
            .build()

        client.newCall(request).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                Log.e("MainActivity", "Transcription failed", e)
                runOnUiThread { statusTextView.text = getString(R.string.error_transcription_failed) }
                file.delete()
            }

            override fun onResponse(call: Call, response: Response) {
                if (response.isSuccessful) {
                    val responseBody = response.body?.string()
                    Log.d("MainActivity", "Transcription Response: $responseBody")
                    val transcriptionResponse = responseBody?.let { json.decodeFromString<WhisperResponse>(it) }
                    val transcribedText = transcriptionResponse?.text
                    if (!transcribedText.isNullOrBlank()) {
                        runOnUiThread { statusTextView.text = getString(R.string.status_thinking) }
                        getGeminiResponse(transcribedText)
                    } else {
                        runOnUiThread { statusTextView.text = getString(R.string.error_could_not_understand_audio) }
                    }
                } else {
                    Log.e("MainActivity", "Transcription API error: ${response.code} ${response.message}")
                    response.body?.string()?.let { Log.e("MainActivity", "Transcription API error body: $it")}
                    runOnUiThread { statusTextView.text = getString(R.string.error_api_error) }
                }
                file.delete()
            }
        })
    }

    private fun getGeminiResponse(text: String) {
        val instructedText = "$text - Please translate your response to Urdu and provide only the Urdu translation."
        val jsonBody = """
            {
              "contents": [
                {
                  "parts": [
                    {
                      "text": "$instructedText"
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        val requestBody = jsonBody.toRequestBody("application/json".toMediaType())
        val request = Request.Builder()
            .url("https://generativelanguage.googleapis.com/v1beta/models/gemini-2.0-flash:generateContent?key=$geminiApiKey")
            .post(requestBody)
            .build()

        client.newCall(request).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                Log.e("MainActivity", "Gemini request failed", e)
                runOnUiThread { statusTextView.text = getString(R.string.error_gemini_request_failed) }
            }

            override fun onResponse(call: Call, response: Response) {
                if (response.isSuccessful) {
                    val responseBody = response.body?.string()
                    Log.d("MainActivity", "Gemini Response: $responseBody")
                    val geminiResponse = responseBody?.let { json.decodeFromString<GeminiResponse>(it) }
                    val geminiText = geminiResponse?.candidates?.firstOrNull()?.content?.parts?.firstOrNull()?.text
                    if (!geminiText.isNullOrBlank()) {
                        runOnUiThread { statusTextView.text = getString(R.string.status_speaking) }
                        speakText(geminiText) // This will be Urdu text
                    } else {
                        runOnUiThread { statusTextView.text = getString(R.string.error_no_gemini_response) }
                    }
                } else {
                    Log.e("MainActivity", "Gemini API error: ${response.code} ${response.message}")
                    response.body?.string()?.let { Log.e("MainActivity", "Gemini API error body: $it")}
                    runOnUiThread { statusTextView.text = getString(R.string.error_api_error) }
                }
            }
        })
    }

    private fun speakText(text: String) {
        // Text from Gemini should be in Urdu
        val ttsPayload = UpliftTtsRequest(
            voiceId = "v_8eelc901", // Sana - Urdu Female
            text = text, // Already cleaned if necessary by Gemini or this function
            outputFormat = "MP3_22050_128"
        )
        val jsonBody = json.encodeToString(ttsPayload)

        val requestBody = jsonBody.toRequestBody("application/json".toMediaType())
        val request = Request.Builder()
            .url("https://api.upliftai.org/v1/synthesis/text-to-speech")
            .header("Authorization", "Bearer $upliftApiKey")
            .header("Content-Type", "application/json")
            .post(requestBody)
            .build()

        client.newCall(request).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                Log.e("MainActivity", "Uplift TTS request failed", e)
                runOnUiThread { statusTextView.text = getString(R.string.error_tts_failed) }
            }

            override fun onResponse(call: Call, response: Response) {
                if(response.isSuccessful) {
                    Log.d("MainActivity", "Uplift TTS Audio Duration: ${response.headers.get("x-uplift-ai-audio-duration")}")
                    val speechFile = File(externalCacheDir, "speech.mp3")
                    try {
                        FileOutputStream(speechFile).use { fos ->
                            response.body?.bytes()?.let { fos.write(it) }
                        }
                        if (speechFile.exists() && speechFile.length() > 0) {
                           playAudio(speechFile)
                        } else {
                            Log.e("MainActivity", "Speech file is empty or does not exist after write.")
                            runOnUiThread { statusTextView.text = getString(R.string.error_tts_failed) }
                        }
                    } catch (e: IOException) {
                        Log.e("MainActivity", "Failed to write speech file", e)
                        runOnUiThread { statusTextView.text = getString(R.string.error_tts_failed) }
                    }
                } else {
                    Log.e("MainActivity", "Uplift TTS API error: ${response.code} ${response.message}")
                    response.body?.string()?.let { Log.e("MainActivity", "Uplift TTS API error body: $it")}
                    runOnUiThread { statusTextView.text = getString(R.string.error_api_error) }
                }
            }
        })
    }

    private fun playAudio(file: File) {
        ttsMediaPlayer?.release()
        ttsMediaPlayer = null

        ttsMediaPlayer = MediaPlayer().apply {
            try {
                setDataSource(file.absolutePath)
                prepare()
                start()
                setOnCompletionListener {
                    it.release()
                    ttsMediaPlayer = null
                    runOnUiThread { statusTextView.text = getString(R.string.status_press_and_hold) }
                    file.delete()
                }
                setOnErrorListener { mp, what, extra ->
                    Log.e("MainActivity", "MediaPlayer error: what=$what, extra=$extra")
                    mp.release()
                    ttsMediaPlayer = null
                    runOnUiThread { statusTextView.text = "Playback error" } // Hardcoded string
                    file.delete()
                    true
                }
            } catch (e: IOException) {
                Log.e("MainActivity", "MediaPlayer preparation failed", e)
                releaseAndNullifyTtsMediaPlayer()
                runOnUiThread { statusTextView.text = "Playback error" } // Hardcoded string
                file.delete()
            }
        }
    }

    private fun releaseAndNullifyTtsMediaPlayer() {
        ttsMediaPlayer?.release()
        ttsMediaPlayer = null
    }


    override fun onDestroy() {
        super.onDestroy()
        releaseMediaRecorder()
        releaseAndNullifyTtsMediaPlayer()
        File(externalCacheDir, "recording.mp4").delete()
        File(externalCacheDir, "speech.mp3").delete()
    }

    // Data classes for STT (WhisperResponse) and Gemini (GeminiResponse) remain the same
    @Serializable
    data class WhisperResponse(val text: String)

    @Serializable
    data class GeminiResponse(val candidates: List<Candidate>)

    @Serializable
    data class Candidate(val content: Content)

    @Serializable
    data class Content(val parts: List<Part>)

    @Serializable
    data class Part(val text: String)

    private fun hasPermissions(): Boolean {
        return ActivityCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun requestPermissions() {
        ActivityCompat.requestPermissions(
            this,
            arrayOf(Manifest.permission.RECORD_AUDIO),
            permissionRequestCode
        )
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == permissionRequestCode) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                statusTextView.text = getString(R.string.permission_granted_press_and_hold)
            } else {
                statusTextView.text = getString(R.string.permission_denied_cannot_record)
            }
        }
    }
}
