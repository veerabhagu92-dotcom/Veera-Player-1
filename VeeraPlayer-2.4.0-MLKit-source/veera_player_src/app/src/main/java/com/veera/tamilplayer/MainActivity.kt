package com.veera.tamilplayer

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.text.TextUtils
import android.util.TypedValue
import android.media.AudioManager
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.channels.Channel
import org.json.JSONArray
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.util.VLCVideoLayout
import org.vosk.Model
import java.util.concurrent.atomic.AtomicInteger

class MainActivity : AppCompatActivity() {

    private lateinit var libVLC: LibVLC
    private lateinit var player: MediaPlayer
    private lateinit var subText: TextView
    private lateinit var titleTv: TextView
    private lateinit var statusTv: TextView
    private lateinit var progress: ProgressBar
    private lateinit var seek: SeekBar
    private lateinit var timeTv: TextView
    private lateinit var playBtn: Button
    private lateinit var emptyView: View
    private lateinit var topBar: View
    private lateinit var bottomBar: View
    private lateinit var histRow: LinearLayout
    private val thumbDispatcher: CoroutineDispatcher = java.util.concurrent.Executors.newFixedThreadPool(2).asCoroutineDispatcher()
    private lateinit var histEmpty: TextView

    private var videoPfd: ParcelFileDescriptor? = null
    @Volatile private var cues: List<Cue> = emptyList()
    private var delayS = 0.0
    private var textSp = 20f
    private var subBottomDp = 36            // distance of the subtitle from the bottom edge
    private var subPreview = false          // sample text while the position dialog is open
    private var job: Job? = null
    private var curName = "movie"
    private var curUri: Uri? = null
    private var cacheTag = "emb"
    private var hasVideo = false
    private var pendingSeek = 0L
    private var lastHist = 0L
    private var orientMode = 0
    private var userSeeking = false
    private var histItems: List<Hist> = emptyList()
    private var decMode = 0          // 0 = HW (auto fallback)  1 = HW+ (force)  2 = SW
    private var decFallbackDone = false
    private var aspectIdx = 0
    @Volatile private var subsOn = true
    @Volatile private var tamilOnly = false   // audio->sub mode: show Tamil only (no English flash)
    @Volatile private var sttPct = 0
    @Volatile private var sttTamil = 0
    private lateinit var aspectBtn: Button
    private lateinit var dubBtn: Button
    private var tts: android.speech.tts.TextToSpeech? = null
    private var ttsReady = false
    private var dubOn = false
    private var lastDub: Cue? = null
    private val aspectModes = listOf(
        Pair("FIT", MediaPlayer.ScaleType.SURFACE_BEST_FIT),
        Pair("STRETCH", MediaPlayer.ScaleType.SURFACE_FILL),
        Pair("CROP", MediaPlayer.ScaleType.SURFACE_FIT_SCREEN),
        Pair("16:9", MediaPlayer.ScaleType.SURFACE_16_9),
        Pair("4:3", MediaPlayer.ScaleType.SURFACE_4_3),
        Pair("100%", MediaPlayer.ScaleType.SURFACE_ORIGINAL)
    )
    private val ui = Handler(Looper.getMainLooper())
    private val hideRunnable = Runnable {
        topBar.visibility = View.GONE
        bottomBar.visibility = View.GONE
        liftSub()
    }
    private val backCb = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() { hideHome() }
    }

    private val VIDEO_TYPES = arrayOf("video/*", "application/x-matroska", "video/x-msvideo", "video/avi", "video/x-matroska", "application/octet-stream")

    private val pickVideo = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) openVideo(uri)
    }
    private val pickSub = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) loadSrt(uri)
    }
    private val createSrt = registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) {
            try {
                contentResolver.openOutputStream(uri)?.use { it.write(Srt.build(cues).toByteArray(Charsets.UTF_8)) }
                toast("Tamil .srt save aachu ✅")
            } catch (e: Exception) {
                toast("Save aagala: ${e.message}")
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        // video goes under the notch / camera cutout too (true edge-to-edge)
        if (Build.VERSION.SDK_INT >= 28) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= 30)
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                else WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        setContentView(R.layout.activity_main)
        // video stays full-bleed; only the controls move away from the notch / system bars
        run {
            val padViews = listOf(R.id.topBar, R.id.bottomBar, R.id.emptyView, R.id.subText)
                .mapNotNull { findViewById<View>(it) }
            val base = padViews.associateWith { intArrayOf(it.paddingLeft, it.paddingTop, it.paddingRight, it.paddingBottom) }
            ViewCompat.setOnApplyWindowInsetsListener(findViewById(android.R.id.content)) { _, wi ->
                val ins = wi.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
                for ((v, b) in base) {
                    v.setPadding(b[0] + ins.left, b[1] + ins.top, b[2] + ins.right, b[3] + ins.bottom)
                }
                wi
            }
        }
        WindowInsetsControllerCompat(window, window.decorView).let {
            it.hide(WindowInsetsCompat.Type.systemBars())
            it.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        onBackPressedDispatcher.addCallback(this, backCb)

        subText = findViewById(R.id.subText)
        run {
            val sp = getSharedPreferences("set", MODE_PRIVATE)
            subBottomDp = sp.getInt("sub_bottom", 36).coerceIn(0, 320)
            textSp = sp.getFloat("sub_sp", 20f).coerceIn(12f, 44f)
        }
        applySubStyle()
        titleTv = findViewById(R.id.titleTv)
        statusTv = findViewById(R.id.statusTv)
        progress = findViewById(R.id.progress)
        seek = findViewById(R.id.seek)
        timeTv = findViewById(R.id.timeTv)
        playBtn = findViewById(R.id.btnPlay)
        emptyView = findViewById(R.id.emptyView)
        topBar = findViewById(R.id.topBar)
        bottomBar = findViewById(R.id.bottomBar)
        histRow = findViewById(R.id.histRow)
        histEmpty = findViewById(R.id.histEmpty)
        val videoLayout = findViewById<VLCVideoLayout>(R.id.video)

        orientMode = getSharedPreferences("set", MODE_PRIVATE).getInt("orient", 0)
        run {
            val sp = getSharedPreferences("set", MODE_PRIVATE)
            decMode = if (sp.contains("dec")) sp.getInt("dec", 0).coerceIn(0, 2) else if (sp.getBoolean("hw", true)) 0 else 2
        }
        findViewById<Button>(R.id.btnHw).text = decLabel()
        aspectIdx = getSharedPreferences("set", MODE_PRIVATE).getInt("aspect", 0).coerceIn(0, aspectModes.size - 1)
        aspectBtn = findViewById(R.id.btnAspect)
        subsOn = getSharedPreferences("set", MODE_PRIVATE).getBoolean("subs_on", true)
        findViewById<View>(R.id.btnCC).apply {
            alpha = if (subsOn) 1f else 0.4f
            setOnClickListener { toggleSubs(it) }
        }
        dubBtn = findViewById(R.id.btnDub)
        dubBtn.setOnClickListener { toggleDub() }
        applyOrientation()

        libVLC = LibVLC(this, arrayListOf("--avcodec-threads=0", "--file-caching=5000", "--drop-late-frames", "--skip-frames"))
        player = MediaPlayer(libVLC)
        player.attachViews(videoLayout, null, false, false)
        player.setEventListener(MediaPlayer.EventListener { ev ->
            if (ev.type == MediaPlayer.Event.EncounteredError && decMode != 2 && !decFallbackDone) {
                // heavy / unsupported video on the hardware decoder -> switch to software automatically
                decFallbackDone = true
                ui.post {
                    decMode = 2
                    findViewById<Button>(R.id.btnHw).text = decLabel()
                    toast("⚠️ HW decoder fail aachu → 🐢 Software-ku maathitten")
                    if (videoPfd != null) reloadMedia()
                }
            }
            if (ev.type == MediaPlayer.Event.Playing) {
                // we draw our own (Tamil) subtitles, so hide VLC's built-in ones
                ui.postDelayed({ player.setSpuTrack(-1) }, 1200)
                ui.post { applyAspect(false) }
                if (pendingSeek > 0) {
                    val p = pendingSeek
                    pendingSeek = 0
                    ui.postDelayed({
                        player.setTime(p)
                        toast("▶ Resume: ${fmtT(p)}")
                    }, 700)
                }
            }
        })

        setupGestures(videoLayout)

        val pickVid = View.OnClickListener { pickVideo.launch(VIDEO_TYPES) }
        findViewById<View>(R.id.emptyBtn).setOnClickListener { resumeOrPick() }
        findViewById<View>(R.id.heroCard).setOnClickListener { resumeOrPick() }
        findViewById<View>(R.id.navPlay).setOnClickListener { resumeOrPick() }
        findViewById<View>(R.id.btnHomePick).setOnClickListener(pickVid)
        findViewById<View>(R.id.chipLocal).setOnClickListener(pickVid)
        findViewById<View>(R.id.navFiles).setOnClickListener(pickVid)
        findViewById<View>(R.id.btnPick).setOnClickListener(pickVid)
        findViewById<View>(R.id.btnHome).setOnClickListener { showHome() }
        findViewById<View>(R.id.btnSub).setOnClickListener { showSubMenu() }
        findViewById<View>(R.id.btnAudio).setOnClickListener { pickAudio() }
        findViewById<View>(R.id.btnRot).setOnClickListener { cycleOrientation() }
        findViewById<View>(R.id.btnHw).setOnClickListener { toggleHw() }
        aspectBtn.setOnClickListener { cycleAspect() }
        aspectBtn.setOnLongClickListener { pickAspect(); true }
        playBtn.setOnClickListener { if (player.isPlaying) player.pause() else player.play(); showControls() }
        findViewById<View>(R.id.btnBack).setOnClickListener { player.setTime(maxOf(0L, player.time - 10000)); showControls() }
        findViewById<View>(R.id.btnFwd).setOnClickListener { player.setTime(player.time + 10000); showControls() }
        findViewById<View>(R.id.btnSmall).setOnClickListener { setTextSize(textSp - 2f) }
        findViewById<View>(R.id.btnBig).setOnClickListener { setTextSize(textSp + 2f) }
        findViewById<View>(R.id.btnDm).setOnClickListener { delayS -= 0.5; toast("Sub delay: ${"%.1f".format(delayS)}s"); showControls() }
        findViewById<View>(R.id.btnDp).setOnClickListener { delayS += 0.5; toast("Sub delay: ${"%.1f".format(delayS)}s"); showControls() }

        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                if (fromUser) player.setTime(p.toLong())
            }
            override fun onStartTrackingTouch(s: SeekBar?) { userSeeking = true }
            override fun onStopTrackingTouch(s: SeekBar?) { userSeeking = false }
        })

        refreshHistory()
        topBar.visibility = View.GONE
        bottomBar.visibility = View.GONE
        ui.post(tick)
        handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    @Suppress("DEPRECATION")
    private fun handleIntent(i: Intent?) {
        if (i == null) return
        val uri: Uri? = when (i.action) {
            Intent.ACTION_VIEW -> i.data
            Intent.ACTION_SEND ->
                if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                else i.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
            else -> null
        }
        if (uri != null) openVideo(uri)
    }

    // ---------- small helpers ----------
    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_SHORT).show()

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    // ---------- gestures (MX Player style) ----------
    // left half swipe up/down = brightness | right half = volume | swipe left/right = seek
    // double-tap left / right = -10s / +10s | double-tap centre = play/pause | single tap = controls
    private var gestMode = 0              // 0 none, 1 brightness, 2 volume, 3 seek
    private var gStartBright = 0.5f
    private var gStartVol = 0
    private var gSeekStart = 0L
    private var gSeekTarget = 0L
    private val hudBox by lazy { findViewById<View>(R.id.hudBox) }
    private val hudText by lazy { findViewById<TextView>(R.id.hudText) }
    private val hudBar by lazy { findViewById<ProgressBar>(R.id.hudBar) }
    private val hudHide = Runnable { hudBox.visibility = View.GONE }

    private fun showHud(text: String, frac: Float) {
        hudText.text = text
        if (frac >= 0f) {
            hudBar.visibility = View.VISIBLE
            hudBar.progress = (frac * 1000).toInt()
        } else hudBar.visibility = View.GONE
        hudBox.visibility = View.VISIBLE
        ui.removeCallbacks(hudHide)
        ui.postDelayed(hudHide, 800)
    }

    private fun currentBrightness(): Float {
        val b = window.attributes.screenBrightness
        if (b >= 0f) return b
        return try {
            android.provider.Settings.System.getInt(contentResolver, android.provider.Settings.System.SCREEN_BRIGHTNESS) / 255f
        } catch (_: Exception) {
            0.5f
        }
    }

    private fun setupGestures(target: View) {
        val audio = getSystemService(AUDIO_SERVICE) as AudioManager
        val gd = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                toggleControls()
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                val w = target.width.toFloat()
                when {
                    e.x < w * 0.35f -> {
                        player.setTime(maxOf(0L, player.time - 10000))
                        showHud("⏪  −10s", -1f)
                    }
                    e.x > w * 0.65f -> {
                        player.setTime(player.time + 10000)
                        showHud("⏩  +10s", -1f)
                    }
                    else -> {
                        if (player.isPlaying) { player.pause(); showHud("⏸  Pause", -1f) }
                        else { player.play(); showHud("▶  Play", -1f) }
                    }
                }
                return true
            }

            override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
                if (e1 == null) return false
                val w = target.width.toFloat()
                val h = target.height.toFloat()
                val mx = e2.x - e1.x
                val my = e2.y - e1.y
                if (gestMode == 0) {
                    if (Math.abs(mx) < dp(14) && Math.abs(my) < dp(14)) return true
                    gestMode = if (Math.abs(mx) > Math.abs(my)) 3 else if (e1.x < w / 2) 1 else 2
                    when (gestMode) {
                        1 -> gStartBright = currentBrightness()
                        2 -> gStartVol = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
                        3 -> { gSeekStart = player.time; gSeekTarget = gSeekStart }
                    }
                }
                when (gestMode) {
                    1 -> {
                        val v = (gStartBright - my / (h * 0.75f)).coerceIn(0.02f, 1f)
                        val lp = window.attributes
                        lp.screenBrightness = v
                        window.attributes = lp
                        showHud("🔆  ${(v * 100).toInt()}%", v)
                    }
                    2 -> {
                        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                        val f = (gStartVol.toFloat() / max - my / (h * 0.75f)).coerceIn(0f, 1f)
                        val iv = Math.round(f * max)
                        audio.setStreamVolume(AudioManager.STREAM_MUSIC, iv, 0)
                        showHud("${if (iv == 0) "🔇" else "🔊"}  ${(f * 100).toInt()}%", f)
                    }
                    3 -> {
                        val len = player.length
                        if (len > 0) {
                            val d = (mx / w * 120000f).toLong()      // full-width swipe = 2 min
                            gSeekTarget = (gSeekStart + d).coerceIn(0L, len)
                            val diff = (gSeekTarget - gSeekStart) / 1000
                            showHud("${if (diff >= 0) "⏩" else "⏪"}  ${fmtT(gSeekTarget)}  (${if (diff >= 0) "+" else "−"}${Math.abs(diff)}s)", -1f)
                        }
                    }
                }
                return true
            }
        })
        target.setOnTouchListener { _, ev ->
            if (!hasVideo || emptyView.visibility == View.VISIBLE) return@setOnTouchListener false
            gd.onTouchEvent(ev)
            if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) {
                if (gestMode == 3 && gSeekTarget != gSeekStart) player.setTime(gSeekTarget)
                gestMode = 0
            }
            true
        }
    }

    private fun toggleControls() {
        if (topBar.visibility == View.VISIBLE) {
            ui.removeCallbacks(hideRunnable)
            hideRunnable.run()
        } else showControls()
    }

    private fun showControls() {
        if (!hasVideo) return
        topBar.visibility = View.VISIBLE
        bottomBar.visibility = View.VISIBLE
        liftSub()
        ui.removeCallbacks(hideRunnable)
        ui.postDelayed(hideRunnable, 4500)
    }

    private fun setTextSize(sp: Float) {
        textSp = sp.coerceIn(12f, 44f)
        subText.setTextSize(TypedValue.COMPLEX_UNIT_SP, textSp)
        getSharedPreferences("set", MODE_PRIVATE).edit().putFloat("sub_sp", textSp).apply()
        showControls()
    }

    // ---------- subtitle position / size ----------
    private fun applySubStyle() {
        val lp = subText.layoutParams as FrameLayout.LayoutParams
        lp.bottomMargin = dp(subBottomDp)
        subText.layoutParams = lp
        subText.setTextSize(TypedValue.COMPLEX_UNIT_SP, textSp)
    }

    /** While the control bars are visible the subtitle rides above them, so it never hides behind. */
    private fun liftSub() {
        bottomBar.post {
            val up = if (bottomBar.visibility == View.VISIBLE) maxOf(0, bottomBar.height - dp(subBottomDp) + dp(8)).toFloat() else 0f
            subText.animate().translationY(-up).setDuration(150).start()
        }
    }

    private fun saveSubStyle() {
        getSharedPreferences("set", MODE_PRIVATE).edit()
            .putInt("sub_bottom", subBottomDp).putFloat("sub_sp", textSp).apply()
    }

    private fun showSubStyle() {
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(dp(22), dp(6), dp(22), dp(4))

        fun slider(label: String, max: Int, cur: Int, onChange: (Int) -> Unit): SeekBar {
            val t = TextView(this)
            t.text = label
            t.setTextColor(Color.parseColor("#F2C14E"))
            t.typeface = android.graphics.Typeface.create("sans-serif-condensed", android.graphics.Typeface.BOLD)
            t.setPadding(0, dp(10), 0, 0)
            box.addView(t)
            val sb = SeekBar(this)
            sb.max = max
            sb.progress = cur
            sb.progressTintList = android.content.res.ColorStateList.valueOf(Color.parseColor("#E5453B"))
            sb.thumbTintList = android.content.res.ColorStateList.valueOf(Color.parseColor("#F2C14E"))
            sb.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) { if (fromUser) onChange(p) }
                override fun onStartTrackingTouch(s: SeekBar) {}
                override fun onStopTrackingTouch(s: SeekBar) {}
            })
            box.addView(sb)
            return sb
        }

        val posBar = slider("↕  POSITION   (left = keezha  ·  right = mela)", 320, subBottomDp) {
            subBottomDp = it
            applySubStyle()
            liftSub()
        }
        val sizeBar = slider("🔠  SIZE", 32, (textSp - 12f).toInt()) {
            textSp = 12f + it
            applySubStyle()
        }

        subPreview = true
        subText.text = "Sample subtitle · சாம்பிள் சப்டைட்டில்"
        val d = AlertDialog.Builder(this)
            .setTitle("[ SUB POSITION / SIZE ]")
            .setView(box)
            .setPositiveButton("OK", null)
            .setNeutralButton("Reset") { _, _ ->
                subBottomDp = 36
                textSp = 20f
                applySubStyle()
                liftSub()
            }
            .setOnDismissListener {
                subPreview = false
                subText.text = ""
                saveSubStyle()
                showControls()
            }
            .create()
        d.show()
        // dialog at the TOP, no dimming -> the sample subtitle stays visible while you drag
        d.window?.let { w ->
            w.setGravity(android.view.Gravity.TOP)
            w.setDimAmount(0f)
        }
        showControls()
        ui.removeCallbacks(hideRunnable)      // keep bars while adjusting
    }

    private fun fmtT(ms: Long): String {
        val s = maxOf(0L, ms) / 1000
        val h = s / 3600
        val m = (s % 3600) / 60
        val sec = s % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
    }

    private fun status(msg: String) { statusTv.text = if (msg.isEmpty()) "" else "[SYSTEM] $msg" }

    private fun updateStatus(done: Int, total: Int, err: String) {
        progress.max = total
        progress.progress = done
        status(
            if (done >= total) "✅ எல்லா lines-um Tamil-la ($total)"
            else "மொழிபெயர்ப்பு $done / $total" + (if (err.isNotEmpty()) "  ⚠️ $err" else "")
        )
    }


    // ---------- Tamil dubbing (Tamil subtitle -> Tamil voice) ----------
    private fun toggleDub() {
        if (dubOn) {
            dubOn = false
            lastDub = null
            tts?.stop()
            player.volume = 100
            dubBtn.setTextColor(Color.parseColor("#8795B0"))
            toast("🗣 Dub OFF")
            showControls()
            return
        }
        if (tts == null) {
            toast("Tamil voice ready aaguthu…")
            tts = android.speech.tts.TextToSpeech(this) { st ->
                if (st == android.speech.tts.TextToSpeech.SUCCESS) {
                    val r = tts?.setLanguage(java.util.Locale.forLanguageTag("ta-IN"))
                    if (r == android.speech.tts.TextToSpeech.LANG_MISSING_DATA || r == android.speech.tts.TextToSpeech.LANG_NOT_SUPPORTED) {
                        ttsReady = false
                        ui.post { askTtsInstall() }
                    } else {
                        ttsReady = true
                        ui.post { enableDub() }
                    }
                } else {
                    tts = null
                    ui.post { toast("Phone-la text-to-speech engine illa") }
                }
            }
        } else if (ttsReady) enableDub() else askTtsInstall()
        showControls()
    }

    private fun enableDub() {
        dubOn = true
        lastDub = null
        player.volume = 35          // original audio kammi (music/effects-um kekkum)
        dubBtn.setTextColor(Color.parseColor("#FFD36B"))
        toast("🗣 Tamil Dub ON")
    }

    private fun askTtsInstall() {
        AlertDialog.Builder(this)
            .setTitle("Tamil voice illa 😕")
            .setMessage("Phone-oda text-to-speech-la Tamil voice install pannanum. Settings > Text-to-speech > Google > Install voice data > Tamil. Apram 🗣 thirumba press pannunga.")
            .setPositiveButton("Settings thira") { _, _ ->
                try {
                    startActivity(Intent(android.speech.tts.TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA))
                } catch (_: Exception) {
                    try { startActivity(Intent("com.android.settings.TTS_SETTINGS")) } catch (_: Exception) { toast("Settings-la Text-to-speech thedunga") }
                }
            }
            .setNegativeButton("Venam", null)
            .show()
    }

    private fun dubTick(found: Cue?, sec: Double) {
        if (!dubOn || !ttsReady) return
        if (!player.isPlaying) {
            if (lastDub != null) { tts?.stop(); lastDub = null }
            return
        }
        if (found === lastDub) return
        lastDub = found
        val txt = found?.ta
        if (found == null || txt.isNullOrEmpty() || sec - found.s > 1.5) return   // joined late / not translated yet
        val dur = (found.e - found.s).coerceAtLeast(0.8)
        val rate = (txt.length / (dur * 12.0)).coerceIn(0.9, 2.2).toFloat()     // speed up to fit the cue
        tts?.setSpeechRate(rate)
        tts?.speak(txt, android.speech.tts.TextToSpeech.QUEUE_FLUSH, null, "dub${found.s}")
    }

    // ---------- subtitle on / off ----------
    private fun toggleSubs(btn: View) {
        subsOn = !subsOn
        getSharedPreferences("set", MODE_PRIVATE).edit().putBoolean("subs_on", subsOn).apply()
        btn.alpha = if (subsOn) 1f else 0.4f
        if (!subsOn) subText.text = ""
        toast(if (subsOn) "💬 Subtitle ON" else "🚫 Subtitle OFF")
        showControls()
    }

    // ---------- aspect ratio (MX Player style: fit / stretch / crop / 100%) ----------
    private fun applyAspect(announce: Boolean) {
        val m = aspectModes[aspectIdx]
        try { player.setVideoScale(m.second) } catch (_: Exception) {}
        aspectBtn.text = m.first
        if (announce) toast("📐 ${m.first}")
    }

    private fun cycleAspect() {
        aspectIdx = (aspectIdx + 1) % aspectModes.size
        getSharedPreferences("set", MODE_PRIVATE).edit().putInt("aspect", aspectIdx).apply()
        applyAspect(true)
        showControls()
    }

    private fun pickAspect() {
        val names = arrayOf("Fit to screen", "Stretch", "Crop (fill screen)", "16:9", "4:3", "100% (original)")
        AlertDialog.Builder(this)
            .setTitle("[ VIDEO SCALE ]")
            .setSingleChoiceItems(names, aspectIdx) { d, which ->
                aspectIdx = which
                getSharedPreferences("set", MODE_PRIVATE).edit().putInt("aspect", aspectIdx).apply()
                applyAspect(true)
                d.dismiss()
            }
            .show()
        showControls()
    }

    // ---------- decoder (smooth 1080p) ----------
    private fun reloadMedia() {
        val pfd = videoPfd ?: return
        val t = player.time
        try {
            val media = Media(libVLC, pfd.fileDescriptor)
            applyDecoder(media)
            player.setMedia(media)
            media.release()
            pendingSeek = t
            player.play()
        } catch (e: Exception) {
            toast("Decoder maatha mudiyala: ${e.message}")
        }
    }

    /**
     * HW / HW+ : full quality (hardware does the decoding).
     * SW : only here we trade a little sharpness for speed (skip deblocking on non-reference frames).
     */
    private fun applyDecoder(media: Media) {
        media.setHWDecoderEnabled(decMode != 2, decMode == 1)
        if (decMode == 2) {
            media.addOption(":avcodec-skiploopfilter=1")
            media.addOption(":avcodec-fast")
        }
    }

    private fun decLabel() = when (decMode) { 1 -> "⚡HW+"; 2 -> "🐢SW"; else -> "⚡HW" }

    /** HW (smooth, auto fallback) -> HW+ (force hardware, best for 4K / HEVC / 10-bit) -> SW (compatible). */
    private fun toggleHw() {
        decMode = (decMode + 1) % 3
        getSharedPreferences("set", MODE_PRIVATE).edit().putInt("dec", decMode).apply()
        findViewById<Button>(R.id.btnHw).text = decLabel()
        toast(when (decMode) {
            1 -> "⚡ HW+ : hardware decoder force (4K / HEVC / high bitrate-ku best)"
            2 -> "🐢 Software decoder (compatible, CPU athigam)"
            else -> "⚡ HW : hardware, problem-na thaaney software-ku maarum"
        })
        if (videoPfd != null) reloadMedia()
        showControls()
    }

    // ---------- orientation (MX style: Auto / Landscape / Portrait / Locked) ----------
    private fun applyOrientation() {
        requestedOrientation = when (orientMode) {
            1 -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            2 -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            3 -> ActivityInfo.SCREEN_ORIENTATION_LOCKED          // stay exactly as it is now
            else -> ActivityInfo.SCREEN_ORIENTATION_USER         // follows the phone's own auto-rotate setting
        }
        findViewById<Button>(R.id.btnRot)?.text = when (orientMode) { 1 -> "↔"; 2 -> "↕"; 3 -> "🔒"; else -> "🔄" }
    }

    private fun cycleOrientation() {
        orientMode = (orientMode + 1) % 4
        getSharedPreferences("set", MODE_PRIVATE).edit().putInt("orient", orientMode).apply()
        applyOrientation()
        toast(when (orientMode) {
            1 -> "↔ Landscape"
            2 -> "↕ Portrait"
            3 -> "🔒 Rotation locked"
            else -> "🔄 Auto (phone-oda auto-rotate setting-ah follow pannum)"
        })
        showControls()
    }

    // ---------- history / home ----------
    private fun resumeOrPick() {
        val h = histItems.firstOrNull()
        if (h == null) {
            pickVideo.launch(VIDEO_TYPES)
        } else if (hasVideo && curUri?.toString() == h.uri) {
            hideHome()
            showControls()
            player.play()
        } else {
            openVideo(Uri.parse(h.uri))
        }
    }

    private fun roundClip(v: View, rDp: Int, topOnly: Boolean = false) {
        val r = dp(rDp).toFloat()
        v.outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(view: View, outline: android.graphics.Outline) {
                val ext = if (topOnly) r else 0f
                outline.setRoundRect(0, 0, view.width, (view.height + ext).toInt(), r)
            }
        }
        v.clipToOutline = true
    }

    /** Video frame (at the watched position) cached as a small jpg. null -> placeholder stays. */
    private fun thumbFor(h: Hist): Bitmap? {
        val dir = java.io.File(cacheDir, "thumbs")
        dir.mkdirs()
        val f = java.io.File(dir, "t${h.uri.hashCode()}.jpg")
        if (f.exists() && f.lastModified() + 5 * 60_000L > h.ts) {
            BitmapFactory.decodeFile(f.path)?.let { return it }
        }
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(this, Uri.parse(h.uri))
            val at = if (h.pos > 0) h.pos * 1000L else 5_000_000L
            val bm = (if (Build.VERSION.SDK_INT >= 27)
                r.getScaledFrameAtTime(at, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 480, 270)
            else r.getFrameAtTime(at, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)) ?: return null
            val w = 480
            val hh = (bm.height * (w.toFloat() / bm.width)).toInt().coerceAtLeast(1)
            val sc = Bitmap.createScaledBitmap(bm, w, hh, true)
            f.outputStream().use { sc.compress(Bitmap.CompressFormat.JPEG, 80, it) }
            return sc
        } catch (_: Exception) {
            return null
        } finally {
            try { r.release() } catch (_: Exception) {}
        }
    }

    private fun loadThumb(h: Hist, iv: ImageView) {
        iv.tag = h.uri
        lifecycleScope.launch {
            val bmp = withContext(thumbDispatcher) { thumbFor(h) }
            if (bmp != null && iv.tag == h.uri) iv.setImageBitmap(bmp)
        }
    }

    private fun historyCard(h: Hist): View {
        val card = LinearLayout(this)
        card.orientation = LinearLayout.VERTICAL
        card.setBackgroundResource(R.drawable.card_item)
        val clp = LinearLayout.LayoutParams(dp(164), ViewGroup.LayoutParams.WRAP_CONTENT)
        clp.rightMargin = dp(10)
        card.layoutParams = clp

        val frame = FrameLayout(this)
        frame.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(92))
        val img = ImageView(this)
        img.scaleType = ImageView.ScaleType.CENTER_CROP
        img.setBackgroundResource(R.drawable.thumb_bg)
        img.layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        roundClip(img, 12, true)
        frame.addView(img)

        val badge = TextView(this)
        badge.text = if (h.dur > 0) fmtT(h.dur) else "--:--"
        badge.setTextColor(Color.WHITE)
        badge.textSize = 10f
        badge.typeface = android.graphics.Typeface.MONOSPACE
        badge.setBackgroundResource(R.drawable.badge)
        badge.setPadding(dp(6), dp(2), dp(6), dp(2))
        val blp = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        blp.gravity = android.view.Gravity.BOTTOM or android.view.Gravity.START
        blp.leftMargin = dp(6)
        blp.bottomMargin = dp(8)
        badge.layoutParams = blp
        frame.addView(badge)

        val pb = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
        pb.max = 1000
        pb.progress = if (h.dur > 0) ((h.pos * 1000) / h.dur).toInt().coerceIn(0, 1000) else 0
        pb.progressTintList = android.content.res.ColorStateList.valueOf(Color.parseColor("#E5453B"))
        pb.progressBackgroundTintList = android.content.res.ColorStateList.valueOf(Color.parseColor("#55FFFFFF"))
        val plp = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(3))
        plp.gravity = android.view.Gravity.BOTTOM
        pb.layoutParams = plp
        frame.addView(pb)
        card.addView(frame)

        val t = TextView(this)
        t.text = h.name
        t.setTextColor(Color.parseColor("#EAF0FF"))
        t.typeface = android.graphics.Typeface.create("sans-serif-condensed", android.graphics.Typeface.BOLD)
        t.textSize = 13f
        t.maxLines = 1
        t.ellipsize = TextUtils.TruncateAt.END
        t.setPadding(dp(10), dp(8), dp(10), 0)
        card.addView(t)

        val s = TextView(this)
        s.text = "▶ ${fmtT(h.pos)} watched"
        s.setTextColor(Color.parseColor("#8795B0"))
        s.typeface = android.graphics.Typeface.MONOSPACE
        s.textSize = 10f
        s.setPadding(dp(10), dp(2), dp(10), dp(10))
        card.addView(s)

        card.setOnClickListener { openVideo(Uri.parse(h.uri)) }
        card.setOnLongClickListener {
            History.remove(this, h.uri)
            refreshHistory()
            true
        }
        loadThumb(h, img)
        return card
    }

    private fun refreshHistory() {
        val items = History.load(this)
        histItems = items
        histEmpty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE

        roundClip(findViewById(R.id.homeLogo), 12)
        // hero = last watched
        val heroImg = findViewById<ImageView>(R.id.heroImg)
        roundClip(heroImg, 17)
        roundClip(findViewById(R.id.heroFade), 17)
        val top = items.firstOrNull()
        val btn = findViewById<Button>(R.id.emptyBtn)
        val prog = findViewById<ProgressBar>(R.id.heroProg)
        if (top == null) {
            findViewById<TextView>(R.id.heroTitle).text = "VEERA PLAYER"
            findViewById<TextView>(R.id.heroSub).text = "Movie select pannunga"
            btn.text = "📂  OPEN VIDEO"
            prog.progress = 0
            heroImg.tag = null
            heroImg.setImageDrawable(null)
            heroImg.setBackgroundResource(R.drawable.thumb_bg)
        } else {
            findViewById<TextView>(R.id.heroTitle).text = top.name
            findViewById<TextView>(R.id.heroSub).text = "▶ ${fmtT(top.pos)} / ${fmtT(top.dur)}"
            btn.text = "▶  CONTINUE WATCHING"
            prog.progress = if (top.dur > 0) ((top.pos * 1000) / top.dur).toInt().coerceIn(0, 1000) else 0
            heroImg.setBackgroundResource(R.drawable.thumb_bg)
            loadThumb(top, heroImg)
        }

        histRow.removeAllViews()
        for (h in items) histRow.addView(historyCard(h))
    }

    private fun showHome() {
        if (hasVideo) {
            saveHistory()
            player.pause()
        }
        refreshHistory()
        emptyView.visibility = View.VISIBLE
        backCb.isEnabled = hasVideo
        topBar.visibility = View.GONE
        bottomBar.visibility = View.GONE
    }

    private fun hideHome() {
        emptyView.visibility = View.GONE
        backCb.isEnabled = false
    }

    private fun saveHistory() {
        val u = curUri ?: return
        val len = player.length
        if (len <= 0) return
        History.upsert(this, u.toString(), curName, player.time, len)
        lastHist = System.currentTimeMillis()
    }

    // ---------- tick ----------
    private val tick = object : Runnable {
        override fun run() {
            tickUi()
            ui.postDelayed(this, 100)
        }
    }

    private fun tickUi() {
        if (!hasVideo) return
        val len = player.length
        val t = player.time
        if (len > 0) {
            seek.max = len.toInt()
            if (!userSeeking) seek.progress = t.toInt()
        }
        timeTv.text = "${fmtT(t)} / ${fmtT(len)}"
        playBtn.text = if (player.isPlaying) "⏸" else "▶"

        val list = cues
        val sec = t / 1000.0 - delayS
        var lo = 0
        var hi = list.size - 1
        var found: Cue? = null
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val q = list[mid]
            if (sec < q.s) hi = mid - 1
            else if (sec > q.e) lo = mid + 1
            else { found = q; break }
        }
        val txt = if (found != null && subsOn) (found.ta ?: if (tamilOnly) "" else found.en) else ""
        if (!subPreview && subText.text.toString() != txt) subText.text = txt
        dubTick(found, sec)

        if (player.isPlaying && System.currentTimeMillis() - lastHist > 5000) saveHistory()
    }

    private fun pickAudio() {
        val tracks = player.audioTracks?.filter { it.id >= 0 } ?: emptyList()
        if (tracks.isEmpty()) { toast("Audio track ethuvum illa"); return }
        val names = tracks.mapIndexed { i, t -> "${i + 1}.  ${t.name}" }.toTypedArray()
        val sel = tracks.indexOfFirst { it.id == player.audioTrack }.coerceAtLeast(0)
        AlertDialog.Builder(this)
            .setTitle("[ AUDIO TRACK ]")
            .setSingleChoiceItems(names, sel) { d, w ->
                player.setAudioTrack(tracks[w].id)
                toast("🔊 ${tracks[w].name}")
                d.dismiss()
            }
            .show()
        showControls()
    }

    // ---------- subtitle menu: on-demand only (nothing is added automatically) ----------
    private fun ensureSubsOn() {
        if (subsOn) return
        subsOn = true
        getSharedPreferences("set", MODE_PRIVATE).edit().putBoolean("subs_on", true).apply()
        findViewById<View>(R.id.btnCC).alpha = 1f
    }

    private fun clearSubs() {
        job?.cancel()
        cues = emptyList()
        tamilOnly = false
        subText.text = ""
        progress.progress = 0
        status("")
        toast("Sub clear aachu")
    }

    private fun showSubMenu() {
        val u = curUri
        if (u == null) { toast("Mudhalla movie select pannunga"); return }
        val items = arrayOf(
            "📝  Sub TEXT → Tamil   (video-kulla irukkura sub track select pannu)",
            "🎙  AUDIO → Tamil sub   (audio-va kettu create)",
            "📂  .srt / .vtt file load pannu",
            "⬇  Tamil .srt save pannu",
            "↕  Sub position / size maathu",
            "🚫  Sub clear pannu"
        )
        AlertDialog.Builder(this)
            .setTitle("[ SUBTITLE ]")
            .setItems(items) { _, w ->
                when (w) {
                    0 -> extractAndTranslate(u)
                    1 -> chooseAudioTrack(u)
                    2 -> pickSub.launch(arrayOf("*/*"))
                    3 -> if (cues.isEmpty()) toast("Sub ethuvum load aagala") else createSrt.launch("$curName.srt")
                    4 -> showSubStyle()
                    else -> clearSubs()
                }
            }
            .show()
        showControls()
    }

    private fun displayName(uri: Uri): String {
        try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val n = c.getString(0)
                    if (!n.isNullOrBlank()) return n
                }
            }
        } catch (_: Exception) {
        }
        return uri.lastPathSegment ?: "movie"
    }

    // ---------- open video ----------
    private fun openVideo(uri: Uri) {
        job?.cancel()
        decFallbackDone = false
        Translator.src = "en"
        tamilOnly = false
        cues = emptyList()
        cacheTag = "emb"
        subText.text = ""
        progress.progress = 0
        status("")
        val name = displayName(uri)
        try {
            try { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}
            try { videoPfd?.close() } catch (_: Exception) {}
            val pfd = contentResolver.openFileDescriptor(uri, "r") ?: throw IllegalStateException("File open aagala")
            videoPfd = pfd
            val media = Media(libVLC, pfd.fileDescriptor)
            applyDecoder(media)
            player.setMedia(media)
            media.release()
            player.play()
        } catch (e: Exception) {
            toast("Open aagala: permission poiduchu pola. 📂 button-la thirumba select pannunga.")
            showHome()
            return
        }
        curName = name.replace(Regex("\\.[^.]+$"), "")
        curUri = uri
        titleTv.text = name
        hasVideo = true
        hideHome()
        val saved = History.find(this, uri.toString())
        pendingSeek = if (saved != null && saved.pos > 10000 && saved.dur > 0 && saved.pos < saved.dur - 30000) saved.pos else 0L
        History.upsert(this, uri.toString(), name, saved?.pos ?: 0L, saved?.dur ?: 0L)
        showControls()
        status("Sub venumna top-la 💬 SUB press pannunga")
    }

    /** Step 1: list the subtitle tracks inside the video (MKV / MP4) like the audio track list. */
    private fun extractAndTranslate(uri: Uri) {
        job?.cancel()
        lifecycleScope.launch {
            status("Video-kulla irukkura sub tracks-ah thedureen…")
            val tracks = try {
                withContext(Dispatchers.IO) { EmbeddedSubs.list(this@MainActivity, uri) }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: NoSubsException) {
                status(e.message ?: "Subtitle illa")
                askSpeech(uri, e.message ?: "Indha video-la text subtitle illa.")
                return@launch
            } catch (e: Exception) {
                status("Sub tracks padikka mudiyala: ${e.message ?: e.javaClass.simpleName}")
                askSpeech(uri, "Embedded sub padikka mudiyala.")
                return@launch
            }
            if (tracks.isEmpty()) {
                status("Indha video-la subtitle track illa")
                askSpeech(uri, "Indha video-la subtitle track illa.")
                return@launch
            }
            status("${tracks.size} sub track(s) kidaichuduchu")
            AlertDialog.Builder(this@MainActivity)
                .setTitle("[ SUBTITLE TRACK ]")
                .setItems(tracks.mapIndexed { i, t -> t.label(i) }.toTypedArray()) { _, w ->
                    val t = tracks[w]
                    if (!t.text) toast("Idhu image-based sub (text illa). 🎙 AUDIO → Tamil sub use pannunga")
                    else convertTrack(uri, t)
                }
                .setNeutralButton("🎙 Audio-la irundhu") { _, _ -> chooseAudioTrack(uri) }
                .setNegativeButton("Venam", null)
                .show()
        }
    }

    /** Step 2: read the chosen track, then translate it to Tamil (a Tamil track is used as it is). */
    private fun convertTrack(uri: Uri, t: SubTrack) {
        job?.cancel()
        ensureSubsOn()
        tamilOnly = false
        cues = emptyList()
        Translator.src = if (t.isTamil) "en" else t.code
        cacheTag = "emb${t.key}"
        job = lifecycleScope.launch {
            try {
                status("Sub padikkuren…")
                val r = withContext(Dispatchers.IO) {
                    EmbeddedSubs.extract(this@MainActivity, uri, t) { p ->
                        runOnUiThread { progress.max = 100; progress.progress = (p * 100).toInt() }
                    }
                }
                cues = r.cues
                if (t.isTamil) {
                    r.cues.forEach { it.ta = it.en }
                    progress.progress = 100
                    status("✅ Tamil sub: ${r.cues.size} lines (already Tamil, translate venam)")
                    return@launch
                }
                status("Sub kidaichuduchu: ${r.cues.size} lines → Tamil-ku maathuren")
                translateAll()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: NoSubsException) {
                status(e.message ?: "Subtitle illa")
                askSpeech(uri, e.message ?: "Indha video-la text subtitle illa.")
            } catch (e: Exception) {
                status("Sub edukkum podhu error: ${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    private fun loadSrt(uri: Uri) {
        try {
            val text = contentResolver.openInputStream(uri)?.bufferedReader()?.readText() ?: ""
            val list = Srt.parse(text)
            if (list.isEmpty()) { status("Subtitle padikka mudiyala — .srt/.vtt thaana?"); return }
            job?.cancel()
            ensureSubsOn()
            Translator.src = "en"
            tamilOnly = false
            cues = list
            cacheTag = "srt"
            status("${list.size} lines loaded")
            job = lifecycleScope.launch { translateAll() }
        } catch (e: Exception) {
            status("Sub load aagala: ${e.message}")
        }
    }

    // ---------- audio -> subtitles ----------
    private fun askSpeech(uri: Uri, why: String) {
        AlertDialog.Builder(this)
            .setTitle("Subtitle illa 😕")
            .setMessage(
                "$why\n\nAudio-la irundhu Tamil sub create pannalaamaa?\n" +
                    "• English / Hindi / Japanese speech-ah text aakki, Tamil-la maathum\n" +
                    "• Mudhal thadava ~45 MB model download aagum (Wi-Fi nalladhu)\n" +
                    "• 24 nimisha episode-ku konjam nimisham aagum"
            )
            .setPositiveButton("Aamaa, create pannu") { _, _ -> chooseAudioTrack(uri) }
            .setNegativeButton("Venam", null)
            .show()
    }

    private fun chooseAudioTrack(uri: Uri) {
        lifecycleScope.launch {
            val tracks = try {
                withContext(Dispatchers.IO) { SpeechSubs.audioTracks(this@MainActivity, uri) }
            } catch (e: Exception) {
                emptyList()
            }
            if (tracks.isEmpty()) { toast("Audio track kidaikala"); return@launch }
            if (tracks.size == 1) { afterTrack(uri, tracks[0]); return@launch }
            AlertDialog.Builder(this@MainActivity)
                .setTitle("Edhu audio-la irundhu sub create pannanum?")
                .setItems(tracks.map { it.label }.toTypedArray()) { _, which -> afterTrack(uri, tracks[which]) }
                .show()
        }
    }

    /** Pick engine: offline Vosk (en/hi/ja) or online Gemini (Tamil + any language). Output is always Tamil. */
    private fun afterTrack(uri: Uri, tr: AudioTrackInfo) {
        if (tr.code == "ta") { runGemini(uri, tr); return }      // only the online engine can hear Tamil
        val items = arrayOf(
            "📴 Offline · Vosk  (English / Hindi / Japanese → Tamil)",
            "🌐 Online · Gemini  (Tamil + any language → Tamil, free API key venum)",
            "🔑 Gemini API key / model maathu"
        )
        AlertDialog.Builder(this)
            .setTitle("[ ENGINE ]")
            .setItems(items) { _, w ->
                when (w) {
                    0 -> offlineLang(uri, tr)
                    1 -> runGemini(uri, tr)
                    else -> askKey(null)
                }
            }
            .show()
    }

    private fun offlineLang(uri: Uri, tr: AudioTrackInfo) {
        if (tr.code != "") { runSpeech(uri, tr, tr.code); return }
        val names = arrayOf("English", "Hindi", "Japanese")
        val codes = arrayOf("en", "hi", "ja")
        AlertDialog.Builder(this)
            .setTitle("Indha audio-la edhu pesuraanga?")
            .setItems(names) { _, which -> runSpeech(uri, tr, codes[which]) }
            .show()
    }

    private fun askKey(after: (() -> Unit)?) {
        val g = prefs("gem")
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(dp(20), dp(8), dp(20), 0)
        val keyEt = android.widget.EditText(this)
        keyEt.hint = "Gemini API key (aistudio.google.com)"
        keyEt.setSingleLine()
        keyEt.setText(g.getString("key", "") ?: "")
        val modelEt = android.widget.EditText(this)
        modelEt.hint = "Model (default ${GeminiStt.DEFAULT_MODEL})"
        modelEt.setSingleLine()
        modelEt.setText(g.getString("model", "") ?: "")
        box.addView(keyEt)
        box.addView(modelEt)
        AlertDialog.Builder(this)
            .setTitle("🔑 Gemini API")
            .setMessage("Free key: aistudio.google.com → Get API key. Audio Google-ku anuppappadum. Key indha phone-la mattum save aagum.")
            .setView(box)
            .setPositiveButton("Save") { _, _ ->
                g.edit().putString("key", keyEt.text.toString().trim())
                    .putString("model", modelEt.text.toString().trim()).apply()
                toast("Saved ✅")
                after?.invoke()
            }
            .setNegativeButton("Venam", null)
            .show()
    }

    private fun runGemini(uri: Uri, tr: AudioTrackInfo) {
        val g = prefs("gem")
        val key = g.getString("key", "") ?: ""
        if (key.isBlank()) { askKey { runGemini(uri, tr) }; return }
        ensureSubsOn()
        val model = (g.getString("model", "") ?: "").ifBlank { GeminiStt.DEFAULT_MODEL }
        job?.cancel()
        job = lifecycleScope.launch {
            try {
                tamilOnly = true
                sttPct = 0
                cacheTag = "gem${tr.index}"
                val sttKey = "gem:$curName:${tr.index}"
                val cached = loadStt(sttKey)
                if (cached != null) {
                    cached.forEach { it.ta = it.en }
                    cues = cached
                    tamilOnly = false
                    status("Munnadi create panna Tamil sub irukku (${cached.size} lines)")
                    return@launch
                }
                cues = emptyList()
                val acc = ArrayList<Cue>()
                status("🌐 Gemini-ku audio anuppuren…")
                withContext(Dispatchers.IO) {
                    val alive = { isActive }
                    GeminiStt.run(
                        this@MainActivity, uri, tr.index, key, model, player.time * 1000L, alive,
                        { p ->
                            val pc = (p * 100).toInt()
                            runOnUiThread {
                                progress.max = 100
                                progress.progress = pc
                                status("🌐 Gemini Tamil sub $pc%  ·  ${acc.size} lines (paathukittae irukkalam)")
                            }
                        },
                        { c ->
                            synchronized(acc) {
                                acc.add(c)
                                cues = acc.sortedBy { it.s }
                            }
                        }
                    )
                }
                val sorted = synchronized(acc) { acc.sortedBy { it.s } }
                tamilOnly = false
                if (sorted.isEmpty()) {
                    status("Gemini-la speech ethuvum kidaikala. Vera audio track try pannunga.")
                    return@launch
                }
                cues = sorted
                saveStt(sttKey, sorted)
                progress.max = 100
                progress.progress = 100
                status("✅ Tamil sub ready (${sorted.size} lines) — ⬇ button-la save pannalaam")
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                tamilOnly = false
                status(e.message ?: "Gemini error")
            }
        }
    }

    private fun prefs(n: String) = getSharedPreferences(n, Context.MODE_PRIVATE)

    private fun saveStt(key: String, list: List<Cue>) {
        try {
            val a = JSONArray()
            for (c in list) {
                val o = JSONArray()
                o.put(c.s); o.put(c.e); o.put(c.en)
                a.put(o)
            }
            prefs("stt").edit().putString(key, a.toString()).apply()
        } catch (_: Exception) {
        }
    }

    private fun loadStt(key: String): List<Cue>? {
        try {
            val s = prefs("stt").getString(key, null) ?: return null
            val a = JSONArray(s)
            val out = ArrayList<Cue>()
            for (i in 0 until a.length()) {
                val o = a.getJSONArray(i)
                out.add(Cue(o.getDouble(0), o.getDouble(1), o.getString(2)))
            }
            return if (out.isEmpty()) null else out
        } catch (_: Exception) {
            return null
        }
    }

    private fun sttStatus() {
        runOnUiThread {
            status("🎙 Audio→text $sttPct%  ·  Tamil ✔ $sttTamil lines (paathukittae irukkalam)")
        }
    }

    /** Translate a batch with the on-device ML Kit engine; fills Cue.ta. */
    private suspend fun translateCues(batch: List<Cue>): Boolean {
        Translator.onNote = { n -> runOnUiThread { status("மொழிபெயர்ப்பு  $n") } }
        var a = 0
        while (a < 3) {
            try {
                val res = Translator.translateBatch(batch.map { it.en })
                for (i in batch.indices) batch[i].ta = res[i]
                return true
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Translator.lastErr = e.message ?: Translator.lastErr
                runOnUiThread { status("மொழிபெயர்ப்பு retry… ⚠️ ${Translator.lastErr}") }
                delay(1500L * (a + 1))
            }
            a++
        }
        return false
    }

    private fun runSpeech(uri: Uri, tr: AudioTrackInfo, code: String) {
        job?.cancel()
        ensureSubsOn()
        job = lifecycleScope.launch {
            try {
                Translator.src = code
                cacheTag = "stt${tr.index}$code"
                tamilOnly = true            // Tamil is the main subtitle: never flash English
                sttPct = 0
                sttTamil = 0
                val sttKey = "stt:$curName:${tr.index}:$code"
                val cached = loadStt(sttKey)
                if (cached != null) {
                    cues = cached
                    status("Munnadi create panna text irukku (${cached.size} lines)")
                } else {
                    cues = emptyList()
                    val dir = withContext(Dispatchers.IO) {
                        SpeechSubs.ensureModel(this@MainActivity, code) { m, p ->
                            runOnUiThread {
                                if (p >= 0) {
                                    progress.max = 100
                                    progress.progress = (p * 100).toInt()
                                    status("$m ${(p * 100).toInt()}%")
                                } else status(m)
                            }
                        }
                    }
                    status("Speech model load aaguthu…")
                    val acc = ArrayList<Cue>()
                    // recognised lines flow straight into the translators -> Tamil appears while transcribing
                    val chan = Channel<Cue>(Channel.UNLIMITED)
                    try {
                        coroutineScope {
                            repeat(2) {
                                launch(Dispatchers.IO) {
                                    while (true) {
                                        val first = chan.receiveCatching().getOrNull() ?: break
                                        delay(500)   // let a few more lines pile up -> bigger batch
                                        val batch = arrayListOf(first)
                                        var chars = first.en.length
                                        while (batch.size < Translator.BATCH_LINES && chars < 1200) {
                                            val n = chan.tryReceive().getOrNull() ?: break
                                            batch.add(n)
                                            chars += n.en.length
                                        }
                                        if (translateCues(batch)) {
                                            sttTamil += batch.size
                                            sttStatus()
                                        }
                                    }
                                }
                            }
                            withContext(Dispatchers.IO) {
                                val model = Model(dir.absolutePath)
                                try {
                                    val alive = { isActive }
                                    SpeechSubs.transcribe(
                                        this@MainActivity, uri, tr.index, model, code, player.time * 1000L,
                                        { p ->
                                            sttPct = (p * 100).toInt()
                                            runOnUiThread { progress.max = 100; progress.progress = sttPct }
                                            sttStatus()
                                        },
                                        { c ->
                                            synchronized(acc) {
                                                acc.add(c)
                                                if (acc.size % 3 == 0) cues = acc.sortedBy { it.s }
                                            }
                                            chan.trySend(c)
                                        },
                                        alive
                                    )
                                } finally {
                                    model.close()
                                    chan.close()
                                }
                            }
                        }
                    } finally {
                        chan.close()
                    }
                    val sorted = synchronized(acc) { acc.sortedBy { it.s } }
                    cues = sorted
                    saveStt(sttKey, sorted)
                }
                if (cues.isEmpty()) {
                    tamilOnly = false
                    status("Audio-la speech ethuvum kidaikala. Vera audio track try pannunga.")
                    return@launch
                }
                translateAll()      // fills any line the live pass missed + saves cache
                tamilOnly = false   // anything that failed to translate may fall back to English
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                status(e.message ?: "Speech error")
            }
        }
    }

    // ---------- translation ----------
    private fun cacheKey(list: List<Cue>) = "ta:$curName:$cacheTag:${list.size}"

    private fun loadCache(key: String, list: List<Cue>) {
        try {
            val s = prefs("tc").getString(key, null) ?: return
            val a = JSONArray(s)
            if (a.length() != list.size) return
            for (i in 0 until a.length()) {
                val t = a.getString(i)
                if (t.isNotEmpty()) list[i].ta = t
            }
        } catch (_: Exception) {
        }
    }

    private fun saveCache(key: String, list: List<Cue>) {
        try {
            val a = JSONArray()
            for (c in list) a.put(c.ta ?: "")
            prefs("tc").edit().putString(key, a.toString()).apply()
        } catch (_: Exception) {
        }
    }

    private suspend fun translateAll() {
        val list = cues
        val total = list.size
        if (total == 0) return
        val key = cacheKey(list)
        loadCache(key, list)

        val doneC = AtomicInteger(list.count { it.ta != null })
        val cur = player.time / 1000.0
        val start = list.indexOfFirst { it.e >= cur }.coerceAtLeast(0)
        val order = (start until total) + (0 until start)
        val todo = order.filter { list[it].ta == null }
        updateStatus(doneC.get(), total, "")

        // ML Kit is on-device: use one sequential worker to avoid competing model operations.
        val batches = Translator.chunk(todo) { list[it].en.length + 1 }
        withContext(Dispatchers.IO) {
            for ((k, batchIndexes) in batches.withIndex()) {
                if (!isActive) break
                val cs = batchIndexes.map { list[it] }
                if (translateCues(cs)) {
                    val d = doneC.addAndGet(cs.size)
                    runOnUiThread { updateStatus(d, total, "") }
                    if (k % 8 == 7) saveCache(key, list)
                } else {
                    val er = Translator.lastErr
                    runOnUiThread { updateStatus(doneC.get(), total, er) }
                }
            }
        }
        saveCache(key, list)
        val d = list.count { it.ta != null }
        if (d == total) updateStatus(total, total, "")
        else updateStatus(d, total, Translator.lastErr.ifEmpty { "Konjam lines miss aachu. Thirumba try pannunga." })
    }

    // ---------- lifecycle ----------
    override fun onPause() {
        super.onPause()
        if (::player.isInitialized) {
            if (hasVideo) saveHistory()
            player.pause()
        }
        tts?.stop()
    }

    override fun onDestroy() {
        super.onDestroy()
        ui.removeCallbacksAndMessages(null)
        job?.cancel()
        Translator.close()
        try { tts?.shutdown() } catch (_: Exception) {}
        try { player.stop(); player.detachViews(); player.release(); libVLC.release() } catch (_: Exception) {}
        try { videoPfd?.close() } catch (_: Exception) {}
    }
}
