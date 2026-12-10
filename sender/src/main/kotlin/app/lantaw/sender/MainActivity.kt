package app.lantaw.sender

import app.lantaw.update.Updater
import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.provider.Settings
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.text.InputFilter
import android.text.InputType
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import app.lantaw.core.AuthMethod
import app.lantaw.core.Credential
import app.lantaw.core.DlnaTv
import app.lantaw.core.PairingLink
import app.lantaw.core.TvAddress
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions

class MainActivity : ComponentActivity() {
    private lateinit var storage: Storage
    private lateinit var finder: TvFinder
    private val players = PlayerFinder { if (CastState.current is CastState.Idle) showHome() }

    /** What to start once Android's prompts are answered. */
    private var pending: ((Intent) -> Unit)? = null
    private var lastTarget: CastTarget? = null
    private var lastWasBrowser = false
    private var lastPlayer: DlnaTv? = null

    private val scanner = registerForActivityResult(ScanContract()) { result ->
        val text = result.contents ?: return@registerForActivityResult
        val link = PairingLink.parse(text)
        if (link == null) {
            toast(R.string.not_lantaw_code)
        } else {
            askToShare(CastTarget(link.tvName, link.address, Credential(AuthMethod.QR, link.token)))
        }
    }

    private var wantsSound = true

    private val filePicker =
        registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { files ->
            Classroom.lesson.setBlank(false)
            if (files.isEmpty() || !Classroom.connected) return@registerForActivityResult
            val clip = ClipData.newRawUri("", files.first())
            files.drop(1).forEach { clip.addItem(ClipData.Item(it)) }
            val intent = Intent(this, PresentActivity::class.java).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            intent.clipData = clip
            startActivity(intent)
        }

    private val cameraPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) openCamera() else toast(R.string.camera_denied)
        }

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            // Casting works either way; without it the Stop notification is just hidden.
            askForSound()
        }

    private val soundPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            // Without it the TV still shows the picture, just silently.
            askForScreen()
        }

    private val screenPermission =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val start = pending ?: return@registerForActivityResult
            pending = null
            val data = result.data
            if (result.resultCode != RESULT_OK || data == null) {
                toast(R.string.permission_denied)
                return@registerForActivityResult
            }
            start(data)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        storage = Storage(this)
        finder = TvFinder(this) { showHome() }

        button(R.id.connect_saved).setOnClickListener { connectSaved() }
        button(R.id.scan_qr).setOnClickListener {
            scanner.launch(
                ScanOptions()
                    .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                    .setPrompt(getString(R.string.scan_prompt))
                    .setBeepEnabled(false)
                    .setOrientationLocked(false),
            )
        }
        button(R.id.enter_code).setOnClickListener { chooseTvForCode() }
        button(R.id.use_browser).setOnClickListener { castToBrowser() }
        button(R.id.help).setOnClickListener { showHelp() }
        button(R.id.session_help).setOnClickListener { showHelp() }
        button(R.id.stop).setOnClickListener { CastService.stop(this) }
        button(R.id.classroom).setOnClickListener { startActivity(Intent(this, TeachActivity::class.java)) }
        button(R.id.document_camera).setOnClickListener {
            if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                openCamera()
            } else {
                cameraPermission.launch(Manifest.permission.CAMERA)
            }
        }
        button(R.id.present).setOnClickListener {
            // Keeps the teacher's list of files off the TV while choosing one.
            Classroom.lesson.setBlank(true)
            filePicker.launch(arrayOf("application/pdf", "image/*"))
        }
        button(R.id.notes).setOnClickListener { startActivity(Intent(this, NotesActivity::class.java)) }
        button(R.id.no_wifi).setOnClickListener { showHotspotHelp() }
        button(R.id.back).setOnClickListener { CastState.current = CastState.Idle }
        button(R.id.try_again).setOnClickListener { tryAgain() }
    }

    override fun onStart() {
        super.onStart()
        Updater(this, "Lantaw-Phone.apk", Updater.Texts(
                R.string.update_title, R.string.update_message, R.string.update_now,
                R.string.update_later, R.string.update_downloading, R.string.update_failed, R.string.update_allow,
            )).check { CastState.current is CastState.Idle }
        CastState.observer = { render(it) }
        finder.start()
        players.start()
        render(CastState.current)
    }

    override fun onStop() {
        CastState.observer = null
        finder.stop()
        players.stop()
        super.onStop()
    }

    private fun render(state: CastState) {
        val idle = state is CastState.Idle
        view<View>(R.id.home).visibility = if (idle) View.VISIBLE else View.GONE
        view<View>(R.id.session).visibility = if (idle) View.GONE else View.VISIBLE
        if (idle) {
            showHome()
            return
        }
        val failed = state is CastState.Failed
        view<View>(R.id.browser_info).visibility =
            if (state is CastState.BrowserWaiting && state.address != null) View.VISIBLE else View.GONE
        if (state is CastState.BrowserWaiting) {
            view<TextView>(R.id.browser_address).text = state.address
            view<TextView>(R.id.browser_code).text = state.code
        }
        button(R.id.stop).visibility = if (failed) View.GONE else View.VISIBLE
        val casting = state is CastState.Casting || state is CastState.BrowserCasting
        val tools = if (casting && Classroom.connected) View.VISIBLE else View.GONE
        button(R.id.classroom).visibility = tools
        button(R.id.document_camera).visibility = tools
        button(R.id.present).visibility = tools
        button(R.id.notes).visibility = tools
        button(R.id.try_again).visibility = if (failed) View.VISIBLE else View.GONE
        button(R.id.back).visibility = if (failed) View.VISIBLE else View.GONE
        view<TextView>(R.id.session_text).text = when (state) {
            is CastState.Connecting -> getString(R.string.state_connecting, state.tvName)
            is CastState.Casting -> getString(R.string.state_casting, state.tvName)
            is CastState.Reconnecting -> getString(R.string.state_reconnecting, state.tvName)
            is CastState.BrowserWaiting ->
                getString(if (state.address == null) R.string.browser_no_wifi else R.string.browser_waiting)
            CastState.BrowserCasting -> getString(R.string.browser_casting)
            is CastState.TvPlaying -> getString(R.string.state_playing, state.tvName)
            is CastState.Failed -> getString(state.message)
            CastState.Idle -> ""
        }
    }

    private fun tryAgain() {
        val problem = (CastState.current as? CastState.Failed)?.message
        CastState.current = CastState.Idle
        val last = lastTarget
        val saved = storage.savedTv
        val player = lastPlayer
        when {
            player != null -> playOn(player)
            lastWasBrowser -> castToBrowser()
            problem in NEEDS_NEW_CODE -> chooseTvForCode()
            // We paired with it, so its code is used up: connect from memory instead.
            saved != null && (last == null || saved.address == last.address) -> connectSaved()
            last != null -> askToShare(last)
        }
    }

    private fun showHome() {
        val saved = storage.savedTv
        view<View>(R.id.first_run).visibility = if (saved == null) View.VISIBLE else View.GONE
        button(R.id.connect_saved).apply {
            visibility = if (saved == null) View.GONE else View.VISIBLE
            text = saved?.let { getString(R.string.connect_to, it.name) }
        }

        val others = finder.tvs.filter { it.id != saved?.id }
        // A TV running Lantaw TV is better reached that way, so do not list it twice.
        val lantawHosts = finder.tvs.map { it.address.host } + listOfNotNull(saved?.address?.host)
        val screens = players.tvs.filter { it.host !in lantawHosts }
        view<TextView>(R.id.search_status).apply {
            val nothing = others.isEmpty() && screens.isEmpty()
            setText(if (nothing) R.string.searching else R.string.found_tvs)
            // Nothing left to search for once the remembered TV is the one we can see.
            visibility = if (nothing && finder.tvs.isNotEmpty()) View.GONE else View.VISIBLE
        }
        val list = view<LinearLayout>(R.id.found_list)
        list.removeAllViews()
        for (tv in others) {
            list.addView(
                Button(this).apply {
                    text = getString(R.string.connect_to, tv.name)
                    minHeight = dp(64)
                    setOnClickListener { askForCode(tv) }
                },
            )
        }
        for (tv in screens) {
            list.addView(
                Button(this).apply {
                    text = getString(R.string.play_on, tv.name)
                    minHeight = dp(64)
                    setOnClickListener { playOn(tv) }
                },
            )
        }
    }

    private fun connectSaved() {
        val saved = storage.savedTv ?: return
        // The TV's address can change, so prefer what we can see on the network now.
        val address = finder.tvs.firstOrNull { it.id == saved.id }?.address ?: saved.address
        askToShare(CastTarget(saved.name, address, Credential(AuthMethod.REMEMBERED, saved.secret)))
    }

    private fun chooseTvForCode() {
        val tvs = finder.tvs
        if (tvs.isEmpty()) {
            askForCode(null)
            return
        }
        val names = tvs.map { it.name } + getString(R.string.other_tv)
        AlertDialog.Builder(this)
            .setTitle(R.string.pick_tv)
            .setItems(names.toTypedArray()) { _, index -> askForCode(tvs.getOrNull(index)) }
            .show()
    }

    /** [tv] is null when it was not found automatically, so we also ask for its address. */
    private fun askForCode(tv: FoundTv?) {
        val code = EditText(this).apply {
            setHint(R.string.code_hint)
            inputType = InputType.TYPE_CLASS_NUMBER
            filters = arrayOf(InputFilter.LengthFilter(4))
            textSize = 28f
        }
        val address = EditText(this).apply {
            setHint(R.string.address_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        }
        val fields = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), 0)
            addView(code)
            if (tv == null) addView(address)
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.code_title)
            .setView(fields)
            .setPositiveButton(R.string.connect, null)
            .setNegativeButton(R.string.cancel, null)
            .show()
        // Set after show() so a typing mistake does not close the dialog.
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val pin = code.text.toString()
            val destination = tv?.address ?: TvAddress.parse(address.text.toString())
            when {
                pin.length != 4 -> code.error = getString(R.string.bad_code)
                destination == null -> address.error = getString(R.string.bad_address)
                else -> {
                    dialog.dismiss()
                    askToShare(CastTarget(tv?.name ?: "TV", destination, Credential(AuthMethod.PIN, pin)))
                }
            }
        }
    }

    private fun askToShare(target: CastTarget) = explainThenShare { permission ->
        lastTarget = target
        lastWasBrowser = false
        lastPlayer = null
        CastState.current = CastState.Connecting(target.tvName)
        CastService.start(this, target, permission)
    }

    private fun castToBrowser() = explainThenShare { permission ->
        lastWasBrowser = true
        lastPlayer = null
        CastService.startBrowser(this, permission)
    }

    private fun playOn(tv: DlnaTv) = explainThenShare(withSound = false) { permission ->
        lastPlayer = tv
        CastState.current = CastState.Connecting(tv.name)
        CastService.startPlayer(this, tv, permission)
    }

    /** Explains Android's screen capture prompt before it appears. */
    private fun explainThenShare(withSound: Boolean = true, start: (Intent) -> Unit) {
        AlertDialog.Builder(this)
            .setTitle(R.string.permission_title)
            .setMessage(getText(R.string.permission_text))
            .setPositiveButton(R.string.continue_button) { _, _ ->
                pending = start
                wantsSound = withSound
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                ) {
                    notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    askForSound()
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun askForSound() {
        if (wantsSound && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
        ) {
            soundPermission.launch(Manifest.permission.RECORD_AUDIO)
        } else {
            askForScreen()
        }
    }

    private fun askForScreen() {
        val manager = getSystemService(MediaProjectionManager::class.java)
        screenPermission.launch(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                // Ask for the whole screen, so the user does not have to choose "a single app" or not.
                manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
            } else {
                manager.createScreenCaptureIntent()
            },
        )
    }

    private fun openCamera() = startActivity(Intent(this, CameraActivity::class.java))

    private fun showHotspotHelp() {
        AlertDialog.Builder(this)
            .setTitle(R.string.no_wifi_here)
            .setMessage(getText(R.string.hotspot_text))
            .setPositiveButton(R.string.open_settings) { _, _ ->
                try {
                    startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS))
                } catch (e: ActivityNotFoundException) {
                    startActivity(Intent(Settings.ACTION_SETTINGS))
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun showHelp() {
        AlertDialog.Builder(this)
            .setTitle(R.string.not_working)
            .setMessage(getText(R.string.help_text))
            .setPositiveButton(R.string.ok, null)
            .show()
    }

    private fun toast(message: Int) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private fun button(id: Int): Button = findViewById(id)

    private fun <T : View> view(id: Int): T = findViewById(id)

    private companion object {
        val NEEDS_NEW_CODE = setOf(R.string.error_wrong_code, R.string.error_locked, R.string.error_forgotten)
    }
}
