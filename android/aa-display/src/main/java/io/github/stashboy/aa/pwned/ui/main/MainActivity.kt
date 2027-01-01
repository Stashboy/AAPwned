package io.github.stashboy.aa.pwned.ui.main

import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.os.Build
import android.os.Bundle
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.text.Editable
import android.text.TextWatcher
import android.util.Base64
import androidx.activity.result.contract.ActivityResultContracts
import java.io.ByteArrayOutputStream
import android.text.InputType
import android.util.Log
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.net.toUri
import androidx.core.view.MenuProvider
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputLayout
import com.topjohnwu.superuser.Shell
import io.github.duzhaokun123.template.bases.BaseActivity
import io.github.stashboy.aa.pwned.BuildConfig
import io.github.stashboy.aa.pwned.CoreApi
import io.github.stashboy.aa.pwned.xposed.SystemServiceVersion
import io.github.stashboy.aa.pwned.R
import io.github.stashboy.aa.pwned.databinding.ActivityMainBinding
import io.github.stashboy.aa.pwned.util.AADisplayConfig
import io.github.stashboy.aa.pwned.util.SharedPreferencesAccess
import io.github.nitsuya.template.bases.getAttr

class MainActivity :
    BaseActivity<ActivityMainBinding>(
        ActivityMainBinding::class.java,
        Config.NO_BACK,
        Config.LAYOUT_MATCH_HORI
    ),
    MenuProvider {
    companion object {
        const val TAG = "AADisplay_MainActivity"
        // AAPwned's own built-in car launcher, offered as the default Home Launcher option. The value
        // is the "package/class" component string (kept in sync with AaVirtualDisplayAdapter.BUILTIN_LAUNCHER),
        // which resolveLauncherPackage resolves via resolveLaunchComponent.
        const val BUILTIN_LAUNCHER = "io.github.stashboy.aa.pwned/.ui.launcher.AaBuiltinLauncherActivity"
        const val BUILTIN_LAUNCHER_LABEL = "AAPwned Launcher (built-in)"
    }

    private data class LauncherOption(
        val packageName: String,
        val label: String
    ) {
        val displayName: String
            get() = when {
                packageName == BUILTIN_LAUNCHER -> label
                label.equals(packageName, ignoreCase = true) -> packageName
                else -> "$label ($packageName)"
            }
    }

    private data class DelayOption(
        val seconds: Int,
        val label: String
    )

    private val appConfig by lazy {
        SharedPreferencesAccess.openForHooks(this, AADisplayConfig.ConfigName)
    }

    private var launcherOptions: List<LauncherOption> = emptyList()
    private var launcherDisplayToPackage: Map<String, String> = emptyMap()
    private var delayOptions: List<DelayOption> = emptyList()
    private var delayDisplayToSeconds: Map<String, Int> = emptyMap()
    private var defaultHomePackage: String? = null
    private var savedLauncherPackage: String? = null
    private var savedDelayDestroyTime: Int = 180
    private var savedAutoOpen: Boolean = false
    private var savedDisableWazeOnAa: Boolean = false
    // "Launch on connect": "" = None.
    private var autoLaunchOptions: List<LauncherOption> = emptyList()
    private var autoLaunchDisplayToPackage: Map<String, String> = emptyMap()
    private var savedAutoLaunchPackage: String = ""
    private var savedBgMode: String = "device"
    private var savedBgColor: Int = Color.BLACK
    private var savedBgImageB64: String? = null
    private var pendingBgImageB64: String? = null
    private var bgModeDisplayToValue: Map<String, String> = emptyMap()
    private var bgUserEdited = false
    private var bindingBackground = false
    // Display DPI: savedDisplayDpi 0 = Auto, 100..400 = Custom.
    private var savedDisplayDpi: Int = 0
    private var dpiModeDisplayToValue: Map<String, String> = emptyMap()
    private var dpiUserEdited = false
    private var bindingDpi = false

    private val pickBackgroundImage =
        registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            if (uri != null) onBackgroundImagePicked(uri)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        ActivityMainBinding.inflate(LayoutInflater.from(this))
        super.onCreate(savedInstanceState)
        SharedPreferencesAccess.makeReadableForHooks(this, AADisplayConfig.ConfigName)
        addMenuProvider(this, this)
    }

    override fun initViews() {
        super.initViews()
        setupSettingControls()
    }

    @SuppressLint("SetTextI18n")
    override fun initData() {
        // The system service reports SystemServiceVersion.VERSION (0 when the hook is not live).
        // Only a mismatch there needs a reboot; app-side updates reload by force-stopping
        // Android Auto, like a Play Store update.
        val buildTime = CoreApi.buildTime
        Log.d(TAG, "system service version: $buildTime, expected ${SystemServiceVersion.VERSION}")
        when (buildTime) {
            0L -> {
                baseBinding.ivIcon.setImageResource(R.drawable.ic_error_outline_24)
                baseBinding.tvActive.setText(R.string.not_activated)
                baseBinding.tvVersion.text = ""
                val colorError = android.R.attr.colorError
                val colorOnError = theme.getAttr(com.google.android.material.R.attr.colorOnError).data
                baseBinding.mcvStatus.setCardBackgroundColor(colorError)
                baseBinding.mcvStatus.outlineAmbientShadowColor = colorError
                baseBinding.mcvStatus.outlineSpotShadowColor = colorError
                baseBinding.tvActive.setTextColor(colorOnError)
                baseBinding.tvVersion.setTextColor(colorOnError)
            }

            SystemServiceVersion.VERSION -> {
                baseBinding.ivIcon.setImageResource(R.drawable.ic_round_check_circle_24)
                baseBinding.tvActive.setText(R.string.activated)
                val systemVersionName = CoreApi.versionName
                baseBinding.tvVersion.text =
                    if (systemVersionName.isNullOrEmpty() || systemVersionName == BuildConfig.VERSION_NAME) {
                        BuildConfig.VERSION_NAME
                    } else {
                        "${BuildConfig.VERSION_NAME}\nsystem service: $systemVersionName"
                    }
            }

            else -> {
                baseBinding.ivIcon.setImageResource(R.drawable.ic_warning_amber_24)
                baseBinding.tvActive.setText(R.string.need_reboot)
                baseBinding.tvVersion.text =
                    "system: ${CoreApi.versionName}\nmodule: ${BuildConfig.VERSION_NAME}"
                baseBinding.mcvStatus.setCardBackgroundColor(
                    MaterialColors.harmonizeWithPrimary(this, getColor(R.color.color_warning))
                )
                baseBinding.mcvStatus.setOnClickListener {
                    MaterialAlertDialogBuilder(this)
                        .setTitle(R.string.need_reboot)
                        .setPositiveButton(R.string.reboot) { _, _ ->
                            Shell.getShell().newJob().add("reboot").exec()
                        }
                        .show()
                }
            }
        }

        if (Build.VERSION.PREVIEW_SDK_INT != 0) {
            baseBinding.systemVersion.text =
                "${Build.VERSION.CODENAME} Preview (API ${Build.VERSION.SDK_INT})"
        } else {
            baseBinding.systemVersion.text = "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"
        }
        baseBinding.rootPrivilege.text = if (Shell.getShell().isRoot) "YES" else "NO"
        refreshSettingControls()
    }

    override fun onResume() {
        super.onResume()
        refreshSettingControls()
    }

    override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
        menuInflater.inflate(R.menu.menu_main, menu)
    }

    override fun onMenuItemSelected(menuItem: MenuItem): Boolean {
        return when (menuItem.itemId) {
            R.id.github -> {
                startActivity(Intent(Intent.ACTION_VIEW).apply {
                    data = "https://github.com/Stashboy/AAPwned".toUri()
                })
                true
            }

            else -> false
        }
    }

    private fun setupSettingControls() {
        baseBinding.switchAutoOpen.setOnCheckedChangeListener { _, _ ->
            updateSaveButtonState()
        }

        baseBinding.switchDisableWazeOnAa.setOnCheckedChangeListener { _, _ ->
            updateSaveButtonState()
        }

        baseBinding.actvLauncherPackage.apply {
            inputType = InputType.TYPE_NULL
            keyListener = null
            threshold = 0
            isCursorVisible = false
            isLongClickable = false
            showSoftInputOnFocus = false
            setTextIsSelectable(false)
            setOnClickListener {
                showAllLauncherOptions()
            }
            setOnFocusChangeListener { _, hasFocus ->
                if (hasFocus) {
                    showAllLauncherOptions()
                }
                if (!hasFocus) {
                    validateLauncherSelection()
                }
            }
            setOnItemClickListener { _, _, _, _ ->
                validateLauncherSelection()
                updateSaveButtonState()
            }
        }

        baseBinding.actvAutoLaunchPackage.apply {
            inputType = InputType.TYPE_NULL
            keyListener = null
            threshold = 0
            isCursorVisible = false
            isLongClickable = false
            showSoftInputOnFocus = false
            setTextIsSelectable(false)
            setOnClickListener { showAllAutoLaunchOptions() }
            setOnFocusChangeListener { _, hasFocus -> if (hasFocus) showAllAutoLaunchOptions() }
            setOnItemClickListener { _, _, _, _ -> updateSaveButtonState() }
        }

        baseBinding.actvDelayDestroyTime.apply {
            inputType = InputType.TYPE_NULL
            keyListener = null
            threshold = 0
            isCursorVisible = false
            isLongClickable = false
            showSoftInputOnFocus = false
            setTextIsSelectable(false)
            setOnClickListener {
                showAllDelayOptions()
            }
            setOnFocusChangeListener { _, hasFocus ->
                if (hasFocus) {
                    showAllDelayOptions()
                }
                if (!hasFocus) {
                    validateDelaySelection(showError = true)
                }
            }
            setOnItemClickListener { _, _, _, _ ->
                validateDelaySelection(showError = false)
                updateSaveButtonState()
            }
        }

        setupBackgroundControls()
        setupDpiControls()

        baseBinding.btnSave.setOnClickListener {
            persistSettings()
        }
    }

    private fun setupBackgroundControls() {
        val modeLabels = listOf(
            getString(R.string.bg_mode_device),
            getString(R.string.bg_mode_color),
            getString(R.string.bg_mode_image)
        )
        bgModeDisplayToValue = mapOf(
            modeLabels[0] to "device",
            modeLabels[1] to "color",
            modeLabels[2] to "image"
        )
        baseBinding.actvBgMode.apply {
            inputType = InputType.TYPE_NULL
            keyListener = null
            threshold = 0
            isCursorVisible = false
            showSoftInputOnFocus = false
            setAdapter(ArrayAdapter(this@MainActivity, android.R.layout.simple_list_item_1, modeLabels))
            setOnClickListener {
                (adapter as? ArrayAdapter<*>)?.filter?.filter(null)
                showDropDown()
            }
            setOnItemClickListener { _, _, _, _ ->
                bgUserEdited = true
                applyBackgroundModeVisibility()
                updateSaveButtonState()
            }
        }
        baseBinding.etBgColor.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (!bindingBackground) bgUserEdited = true
                val c = parseHexColor(s?.toString())
                if (c != null) {
                    baseBinding.vBgColorPreview.setBackgroundColor(c)
                    baseBinding.tilBgColor.error = null
                }
                updateSaveButtonState()
            }
        })
        baseBinding.btnPickImage.setOnClickListener { pickBackgroundImage.launch("image/*") }
        baseBinding.btnClearImage.setOnClickListener {
            bgUserEdited = true
            pendingBgImageB64 = null
            baseBinding.ivBgPreview.setImageDrawable(null)
            baseBinding.tvBgImageStatus.setText(R.string.bg_image_none)
            updateSaveButtonState()
        }
    }

    private fun bindBackgroundControls() {
        bindingBackground = true
        val label = when (savedBgMode) {
            "color" -> getString(R.string.bg_mode_color)
            "image" -> getString(R.string.bg_mode_image)
            else -> getString(R.string.bg_mode_device)
        }
        baseBinding.actvBgMode.setText(label, false)
        baseBinding.etBgColor.setText(colorToHex(savedBgColor))
        baseBinding.vBgColorPreview.setBackgroundColor(savedBgColor)
        val img = savedBgImageB64
        if (img != null) {
            decodeBase64Bitmap(img)?.let { baseBinding.ivBgPreview.setImageBitmap(it) }
            baseBinding.tvBgImageStatus.setText(R.string.bg_image_selected)
        } else {
            baseBinding.ivBgPreview.setImageDrawable(null)
            baseBinding.tvBgImageStatus.setText(R.string.bg_image_none)
        }
        applyBackgroundModeVisibility()
        bindingBackground = false
    }

    private fun selectedBgMode(): String {
        val raw = baseBinding.actvBgMode.text?.toString()?.trim().orEmpty()
        return bgModeDisplayToValue[raw] ?: "device"
    }

    private fun applyBackgroundModeVisibility() {
        val mode = selectedBgMode()
        baseBinding.llBgColor.visibility = if (mode == "color") View.VISIBLE else View.GONE
        val imageVisible = mode == "image"
        baseBinding.llBgImage.visibility = if (imageVisible) View.VISIBLE else View.GONE
        baseBinding.tvBgImageStatus.visibility = if (imageVisible) View.VISIBLE else View.GONE
    }

    private fun setupDpiControls() {
        val modeLabels = listOf(
            getString(R.string.dpi_mode_auto),
            getString(R.string.dpi_mode_custom)
        )
        dpiModeDisplayToValue = mapOf(
            modeLabels[0] to "auto",
            modeLabels[1] to "custom"
        )
        baseBinding.actvDpiMode.apply {
            inputType = InputType.TYPE_NULL
            keyListener = null
            threshold = 0
            isCursorVisible = false
            showSoftInputOnFocus = false
            setAdapter(ArrayAdapter(this@MainActivity, android.R.layout.simple_list_item_1, modeLabels))
            setOnClickListener {
                (adapter as? ArrayAdapter<*>)?.filter?.filter(null)
                showDropDown()
            }
            setOnItemClickListener { _, _, _, _ ->
                dpiUserEdited = true
                applyDpiModeVisibility()
                updateSaveButtonState()
            }
        }
        baseBinding.etDpiValue.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (!bindingDpi) dpiUserEdited = true
                if (parseDpiValue(s?.toString()) != null) baseBinding.tilDpiValue.error = null
                updateSaveButtonState()
            }
        })
    }

    private fun bindDpiControls() {
        bindingDpi = true
        val custom = savedDisplayDpi in 100..400
        baseBinding.actvDpiMode.setText(
            getString(if (custom) R.string.dpi_mode_custom else R.string.dpi_mode_auto), false
        )
        baseBinding.etDpiValue.setText(if (custom) savedDisplayDpi.toString() else "")
        applyDpiModeVisibility()
        bindingDpi = false
    }

    private fun selectedDpiMode(): String {
        val raw = baseBinding.actvDpiMode.text?.toString()?.trim().orEmpty()
        return dpiModeDisplayToValue[raw] ?: "auto"
    }

    private fun applyDpiModeVisibility() {
        baseBinding.llDpiCustom.visibility = if (selectedDpiMode() == "custom") View.VISIBLE else View.GONE
    }

    /** The custom DPI value (100..400), or null when blank or out of range. */
    private fun parseDpiValue(text: String?): Int? {
        val v = text?.trim()?.toIntOrNull() ?: return null
        return if (v in 100..400) v else null
    }

    private fun parseHexColor(text: String?): Int? {
        val t = text?.trim()?.removePrefix("#") ?: return null
        if (t.length != 6 && t.length != 8) return null
        return runCatching {
            val v = t.toLong(16)
            if (t.length == 6) (0xFF000000L or v).toInt() else v.toInt()
        }.getOrNull()
    }

    private fun colorToHex(c: Int): String = String.format("#%08X", c)

    private fun onBackgroundImagePicked(uri: Uri) {
        val b64 = runCatching {
            val src = contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
                ?: return@runCatching null
            val maxEdge = 1280
            val longest = maxOf(src.width, src.height)
            val scaled = if (longest > maxEdge) {
                val s = maxEdge.toFloat() / longest
                Bitmap.createScaledBitmap(
                    src,
                    (src.width * s).toInt().coerceAtLeast(1),
                    (src.height * s).toInt().coerceAtLeast(1),
                    true
                )
            } else src
            ByteArrayOutputStream().use { bos ->
                scaled.compress(Bitmap.CompressFormat.JPEG, 82, bos)
                Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP)
            }
        }.getOrNull()
        if (b64 == null) {
            Toast.makeText(this, getString(R.string.bg_image_load_failed), Toast.LENGTH_SHORT).show()
            return
        }
        pendingBgImageB64 = b64
        bgUserEdited = true
        baseBinding.actvBgMode.setText(getString(R.string.bg_mode_image), false)
        applyBackgroundModeVisibility()
        decodeBase64Bitmap(b64)?.let { baseBinding.ivBgPreview.setImageBitmap(it) }
        baseBinding.tvBgImageStatus.setText(R.string.bg_image_selected)
        updateSaveButtonState()
    }

    private fun decodeBase64Bitmap(b64: String): Bitmap? = runCatching {
        val bytes = Base64.decode(b64, Base64.NO_WRAP)
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    }.getOrNull()

    private fun refreshSettingControls() {
        savedAutoOpen = AADisplayConfig.AutoOpen.get(appConfig)
        savedDisableWazeOnAa = AADisplayConfig.DisableWazeOnAa.get(appConfig)
        savedLauncherPackage = AADisplayConfig.LauncherPackage.get(appConfig)?.trim().orEmpty()
        savedDelayDestroyTime = AADisplayConfig.DelayDestroyTime.get(appConfig)
        savedAutoLaunchPackage = AADisplayConfig.AutoLaunchPackage.get(appConfig)?.trim().orEmpty()
        baseBinding.switchAutoOpen.isChecked = savedAutoOpen
        baseBinding.switchDisableWazeOnAa.isChecked = savedDisableWazeOnAa

        savedBgMode = AADisplayConfig.AaBgMode.get(appConfig) ?: "device"
        savedBgColor = AADisplayConfig.AaBgColor.get(appConfig)
        savedBgImageB64 = AADisplayConfig.AaBgImage.get(appConfig)
        if (!bgUserEdited) {
            pendingBgImageB64 = savedBgImageB64
            bindBackgroundControls()
        } else {
            applyBackgroundModeVisibility()
        }

        savedDisplayDpi = AADisplayConfig.DisplayDpi.get(appConfig)
        if (!dpiUserEdited) {
            bindDpiControls()
        } else {
            applyDpiModeVisibility()
        }

        detectLauncherEnvironment()
        bindLauncherDropdown()
        bindDelayDropdown()
        bindAutoLaunchDropdown()

        val configuredLauncher = savedLauncherPackage.orEmpty()
        val selected = launcherOptions.firstOrNull { it.packageName == configuredLauncher }
            ?: launcherOptions.firstOrNull { it.packageName == BUILTIN_LAUNCHER }   // default: AAPwned built-in
            ?: launcherOptions.firstOrNull { it.packageName != defaultHomePackage }
            ?: launcherOptions.firstOrNull()
        if (selected != null) {
            baseBinding.actvLauncherPackage.setText(selected.displayName, false)
        } else {
            baseBinding.actvLauncherPackage.setText("", false)
        }

        val selectedAuto = autoLaunchOptions.firstOrNull { it.packageName == savedAutoLaunchPackage }
        baseBinding.actvAutoLaunchPackage.setText(
            selectedAuto?.displayName ?: getString(R.string.auto_launch_none), false
        )

        val selectedDelay = delayOptions.firstOrNull { it.seconds == savedDelayDestroyTime }
            ?: delayOptions.firstOrNull()
        if (selectedDelay != null) {
            baseBinding.actvDelayDestroyTime.setText(selectedDelay.label, false)
        } else {
            baseBinding.actvDelayDestroyTime.setText("", false)
        }

        validateLauncherSelection()
        validateDelaySelection(showError = false)
        updateSaveButtonState()
    }

    private fun detectLauncherEnvironment() {
        val pm = packageManager
        // AAPwned's built-in launcher is always the first (recommended, default) choice.
        launcherOptions = listOf(LauncherOption(BUILTIN_LAUNCHER, BUILTIN_LAUNCHER_LABEL)) + queryLauncherOptions(pm)

        // Still needed by the launcher checks (fallback exclusion, same-launcher guard, Launch-on-connect).
        defaultHomePackage = resolveDefaultHomePackageFallback(pm)
    }

    private fun bindLauncherDropdown() {
        launcherDisplayToPackage = launcherOptions.associate { it.displayName to it.packageName }
        val adapter = ArrayAdapter(
            this,
            android.R.layout.simple_list_item_1,
            launcherOptions.map { it.displayName }
        )
        baseBinding.actvLauncherPackage.setAdapter(adapter)
    }

    private fun bindDelayDropdown() {
        delayOptions = listOf(
            DelayOption(60, getString(R.string.delay_60_seconds)),
            DelayOption(120, getString(R.string.delay_120_seconds)),
            DelayOption(180, getString(R.string.delay_180_seconds))
        )
        delayDisplayToSeconds = delayOptions.associate { it.label to it.seconds }
        val adapter = ArrayAdapter(
            this,
            android.R.layout.simple_list_item_1,
            delayOptions.map { it.label }
        )
        baseBinding.actvDelayDestroyTime.setAdapter(adapter)
    }

    private fun showAllLauncherOptions() {
        @Suppress("UNCHECKED_CAST")
        val adapter = baseBinding.actvLauncherPackage.adapter as? ArrayAdapter<String> ?: return
        // Force-reset filtering so the popup always shows all launcher choices.
        adapter.filter.filter(null)
        baseBinding.actvLauncherPackage.showDropDown()
    }

    /**
     * "Launch on connect" choices: None + apps with a launcher icon, excluding home-screen apps
     * (the Home Launcher list), AAPwned itself and the device's default home.
     */
    private fun bindAutoLaunchDropdown() {
        val pm = packageManager
        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val candidates = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(launcherIntent, PackageManager.ResolveInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(launcherIntent, 0)
        }
        val homePackages = launcherOptions.map { it.packageName }.toSet()
        val options = candidates
            .mapNotNull { resolveInfo ->
                val pkg = resolveInfo.activityInfo?.packageName?.trim().orEmpty()
                if (pkg.isBlank() || pkg == packageName || pkg == defaultHomePackage || pkg in homePackages) return@mapNotNull null
                val label = resolveInfo.loadLabel(pm)?.toString()?.trim().orEmpty().ifBlank { pkg }
                LauncherOption(pkg, label)
            }
            .distinctBy { it.packageName }
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.label })
            .let { list ->
                // Keep a saved app that is no longer listed (uninstalled/disabled) visible instead of
                // silently showing None, so Save does not turn on without a user change.
                val saved = savedAutoLaunchPackage
                if (saved.isNotBlank() && list.none { it.packageName == saved }) {
                    list + LauncherOption(saved, getString(R.string.auto_launch_unavailable))
                } else list
            }
        autoLaunchOptions = options
        val none = getString(R.string.auto_launch_none)
        autoLaunchDisplayToPackage = mapOf(none to "") + options.associate { it.displayName to it.packageName }
        baseBinding.actvAutoLaunchPackage.setAdapter(
            ArrayAdapter(this, android.R.layout.simple_list_item_1, listOf(none) + options.map { it.displayName })
        )
    }

    private fun showAllAutoLaunchOptions() {
        @Suppress("UNCHECKED_CAST")
        val adapter = baseBinding.actvAutoLaunchPackage.adapter as? ArrayAdapter<String> ?: return
        adapter.filter.filter(null)
        baseBinding.actvAutoLaunchPackage.showDropDown()
    }

    /** Selected "Launch on connect" package; "" for None or anything unrecognized. */
    private fun resolveSelectedAutoLaunchPackage(): String {
        val raw = baseBinding.actvAutoLaunchPackage.text?.toString()?.trim().orEmpty()
        return autoLaunchDisplayToPackage[raw] ?: ""
    }

    private fun showAllDelayOptions() {
        @Suppress("UNCHECKED_CAST")
        val adapter = baseBinding.actvDelayDestroyTime.adapter as? ArrayAdapter<String> ?: return
        adapter.filter.filter(null)
        baseBinding.actvDelayDestroyTime.showDropDown()
    }

    private fun queryLauncherOptions(pm: PackageManager): List<LauncherOption> {
        val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val pmCandidates = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(homeIntent, PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_ALL.toLong()))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(homeIntent, PackageManager.MATCH_ALL)
        }

        val pmOptions = pmCandidates
            .mapNotNull { resolveInfo ->
                val activityInfo = resolveInfo.activityInfo ?: return@mapNotNull null
                val pkg = activityInfo.packageName?.trim().orEmpty()
                val cls = activityInfo.name?.trim().orEmpty()
                if (!isLauncherCandidateAllowed(pkg, cls)) return@mapNotNull null
                val label = resolveInfo.loadLabel(pm)?.toString()?.trim().orEmpty().ifBlank { pkg }
                LauncherOption(pkg, label)
            }
            .distinctBy { it.packageName }

        val mergedByPackage = linkedMapOf<String, LauncherOption>()
        pmOptions.forEach { mergedByPackage[it.packageName] = it }

        queryLauncherPackagesViaShell().forEach { pkg ->
            if (mergedByPackage.containsKey(pkg)) return@forEach
            val label = runCatching {
                val appInfo = pm.getApplicationInfo(pkg, 0)
                pm.getApplicationLabel(appInfo).toString().trim().ifBlank { pkg }
            }.getOrDefault(pkg)
            mergedByPackage[pkg] = LauncherOption(pkg, label)
        }

        return mergedByPackage.values.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.label })
    }

    private fun isLauncherCandidateAllowed(pkg: String, cls: String): Boolean {
        if (pkg.isBlank()) return false
        if (
            pkg == "android" ||
            pkg == "com.android.internal.app" ||
            pkg == "com.android.settings" ||
            cls.contains("FallbackHome", ignoreCase = true) ||
            cls.contains("ResolverActivity", ignoreCase = true)
        ) {
            return false
        }
        return true
    }

    private fun queryLauncherPackagesViaShell(): List<String> {
        if (!Shell.getShell().isRoot) return emptyList()

        val output = runCatching {
            Shell.getShell().newJob()
                .add("cmd package query-activities --brief -a android.intent.action.MAIN -c android.intent.category.HOME")
                .exec()
                .out
        }.getOrDefault(emptyList())

        val packageNames = linkedSetOf<String>()
        for (line in output) {
            val trimmed = line.trim()
            if (!trimmed.contains("/")) continue
            val parts = trimmed.split("/", limit = 2)
            if (parts.size != 2) continue
            val pkg = parts[0].trim()
            val cls = parts[1].trim()
            if (!isLauncherCandidateAllowed(pkg, cls)) continue
            packageNames.add(pkg)
        }
        return packageNames.toList()
    }

    private fun resolveDefaultHomePackageFallback(pm: PackageManager): String? {
        val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val resolveInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.resolveActivity(homeIntent, PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong()))
        } else {
            @Suppress("DEPRECATION")
            pm.resolveActivity(homeIntent, PackageManager.MATCH_DEFAULT_ONLY)
        } ?: return null

        val pkg = resolveInfo.activityInfo?.packageName ?: return null
        val cls = resolveInfo.activityInfo?.name.orEmpty()
        return if (
            pkg == "android" ||
            pkg == "com.android.internal.app" ||
            cls.contains("ResolverActivity", ignoreCase = true)
        ) {
            null
        } else {
            pkg
        }
    }

    private fun resolveSelectedLauncherPackage(): String? {
        val raw = baseBinding.actvLauncherPackage.text?.toString()?.trim().orEmpty()
        if (raw.isBlank()) return null
        launcherDisplayToPackage[raw]?.let { return it }
        return launcherOptions.firstOrNull { it.packageName == raw }?.packageName
    }

    private fun resolveSelectedDelaySeconds(): Int? {
        val raw = baseBinding.actvDelayDestroyTime.text?.toString()?.trim().orEmpty()
        if (raw.isBlank()) return null
        delayDisplayToSeconds[raw]?.let { return it }
        return delayOptions.firstOrNull { it.label == raw }?.seconds
    }

    private fun validateLauncherSelection(): Boolean {
        val selectedPackage = resolveSelectedLauncherPackage()

        if (launcherOptions.isEmpty()) {
            baseBinding.tilLauncherPackage.error = getString(R.string.launcher_list_missing)
            hideValidationMessage()
            clearLaunchPackageValidState()
            return false
        }

        if (launcherOptions.size <= 1) {
            baseBinding.tilLauncherPackage.error = getString(R.string.single_launcher_warning)
            hideValidationMessage()
            clearLaunchPackageValidState()
            return false
        }

        if (selectedPackage.isNullOrBlank()) {
            baseBinding.tilLauncherPackage.error = getString(R.string.default_launch_package_empty)
            hideValidationMessage()
            clearLaunchPackageValidState()
            return false
        }

        if (selectedPackage == defaultHomePackage) {
            val errorText = getString(R.string.package_same_error)
            baseBinding.tilLauncherPackage.error = errorText
            hideValidationMessage()
            clearLaunchPackageValidState()
            return false
        }

        baseBinding.tilLauncherPackage.error = null
        applyLaunchPackageValidState()
        showValidationMessage(getString(R.string.package_validation_ok), true)
        return true
    }

    private fun validateDelaySelection(showError: Boolean): Boolean {
        val value = resolveSelectedDelaySeconds()
        val valid = value != null && delayOptions.any { it.seconds == value }
        if (!valid && showError) {
            baseBinding.tilDelayDestroyTime.error = getString(R.string.delay_destroy_time_invalid)
        } else if (valid) {
            baseBinding.tilDelayDestroyTime.error = null
        }
        return valid
    }

    private fun persistSettings() {
        // Background settings are independent of the launcher/delay validation, so they can be
        // saved even when the Home Launcher equals the device default (a valid setup for the owner).
        val bgMode = selectedBgMode()
        val parsedBgColor = parseHexColor(baseBinding.etBgColor.text?.toString())
        if (bgMode == "color" && parsedBgColor == null) {
            baseBinding.tilBgColor.error = getString(R.string.bg_color_invalid)
            updateSaveButtonState()
            return
        }
        val bgColorToSave = parsedBgColor ?: savedBgColor
        val bgImageToSave = pendingBgImageB64.orEmpty()

        // Display DPI is independent of the launcher, like the background. On an invalid Custom value
        // keep the previous DPI and report it in the toast rather than aborting the whole save, so
        // the other valid changes (Auto Open, background, ...) still persist.
        val dpiMode = selectedDpiMode()
        val dpiCustom = parseDpiValue(baseBinding.etDpiValue.text?.toString())
        val dpiInvalid = dpiMode == "custom" && dpiCustom == null
        if (dpiInvalid) baseBinding.tilDpiValue.error = getString(R.string.dpi_value_invalid)
        val saveDpi = !dpiInvalid
        val dpiToSave = if (dpiMode == "custom") (dpiCustom ?: savedDisplayDpi) else 0

        val editor = appConfig.edit()
            .putString(AADisplayConfig.AaBgMode.key, bgMode)
            .putString(AADisplayConfig.AaBgColor.key, bgColorToSave.toString())
            .putString(AADisplayConfig.AaBgImage.key, bgImageToSave)
        if (saveDpi) editor.putString(AADisplayConfig.DisplayDpi.key, dpiToSave.toString())

        val launcherValid = validateLauncherSelection()
        val delayValid = validateDelaySelection(showError = false)
        val launcherPackage = resolveSelectedLauncherPackage()
        val delay = resolveSelectedDelaySeconds()
        // The launcher group (LauncherPackage/AutoLaunchPackage) and the delay each save only when
        // their own validation passes. Everything else is independent of them and always saves, so an
        // invalid launcher no longer silently drops Auto Open / Disable Waze (and the toast below no
        // longer claims success for the parts that were kept unchanged).
        val saveLauncher = launcherValid && launcherPackage != null
        val saveDelay = delayValid && delay != null

        editor.putBoolean(AADisplayConfig.AutoOpen.key, baseBinding.switchAutoOpen.isChecked)
            .putBoolean(AADisplayConfig.DisableWazeOnAa.key, baseBinding.switchDisableWazeOnAa.isChecked)

        var autoLaunchPackage = savedAutoLaunchPackage
        if (saveLauncher) {
            autoLaunchPackage = resolveSelectedAutoLaunchPackage().takeIf { it != launcherPackage }.orEmpty()
            editor.putString(AADisplayConfig.LauncherPackage.key, launcherPackage)
                .putString(AADisplayConfig.AutoLaunchPackage.key, autoLaunchPackage)
        }
        if (saveDelay) {
            editor.putString(AADisplayConfig.DelayDestroyTime.key, delay!!.toString())
        }

        val settingsSaved = editor.commit()
        val readableForHooks = SharedPreferencesAccess.makeReadableForHooks(this, AADisplayConfig.ConfigName)
        if (!settingsSaved || !readableForHooks) {
            Toast.makeText(this, getString(R.string.settings_saved_pref_access_failed), Toast.LENGTH_LONG).show()
            updateSaveButtonState()
            return
        }

        savedBgMode = bgMode
        savedBgColor = bgColorToSave
        savedBgImageB64 = pendingBgImageB64
        bgUserEdited = false
        if (saveDpi) {
            savedDisplayDpi = dpiToSave
            dpiUserEdited = false
        }
        savedAutoOpen = baseBinding.switchAutoOpen.isChecked
        savedDisableWazeOnAa = baseBinding.switchDisableWazeOnAa.isChecked
        if (saveLauncher) {
            savedLauncherPackage = launcherPackage
            savedAutoLaunchPackage = autoLaunchPackage
        }
        if (saveDelay) {
            savedDelayDestroyTime = delay!!
        }

        // Only flag a setting as "not applied" when the user actually tried to change it to an
        // invalid value (so an unrelated save does not nag about a launcher they never touched).
        val skipped = buildList {
            // Only nag about the launcher when the user had one saved and changed it to an invalid
            // value — not when the field was auto-populated on a fresh install in a degenerate
            // (single/no launcher) environment.
            if (!saveLauncher && !savedLauncherPackage.isNullOrEmpty() && launcherPackage != savedLauncherPackage) {
                add(getString(R.string.default_launch_package_title))
            }
            if (!saveDelay && delay != savedDelayDestroyTime) add(getString(R.string.delay_destroy_time_title))
            if (dpiInvalid) add(getString(R.string.dpi_mode_title))
        }
        val message = if (skipped.isEmpty()) {
            getString(R.string.settings_saved_successfully)
        } else {
            getString(R.string.settings_saved_partial, skipped.joinToString(", "))
        }
        Toast.makeText(this, message, if (skipped.isEmpty()) Toast.LENGTH_SHORT else Toast.LENGTH_LONG).show()
        updateSaveButtonState()
    }

    private fun updateSaveButtonState() {
        val enabled = hasPendingChanges()
        baseBinding.btnSave.isEnabled = enabled
        baseBinding.btnSave.alpha = if (enabled) 1f else 0.6f
    }

    private fun hasPendingChanges(): Boolean {
        val currentAutoOpen = baseBinding.switchAutoOpen.isChecked
        val currentDisableWazeOnAa = baseBinding.switchDisableWazeOnAa.isChecked
        val currentLauncher = resolveSelectedLauncherPackage()
        val currentDelay = resolveSelectedDelaySeconds()
        val bgColorNow = parseHexColor(baseBinding.etBgColor.text?.toString())
        val bgChanged = selectedBgMode() != savedBgMode ||
            (bgColorNow != null && bgColorNow != savedBgColor) ||
            pendingBgImageB64 != savedBgImageB64
        val dpiChanged = when (selectedDpiMode()) {
            "custom" -> parseDpiValue(baseBinding.etDpiValue.text?.toString()).let { it != null && it != savedDisplayDpi }
            // Auto: changed only when a real custom value (100..400) was previously stored. Matches
            // bindDpiControls, which shows an out-of-range stored value as Auto.
            else -> savedDisplayDpi in 100..400
        }
        return currentAutoOpen != savedAutoOpen ||
            currentDisableWazeOnAa != savedDisableWazeOnAa ||
            currentLauncher != savedLauncherPackage ||
            resolveSelectedAutoLaunchPackage() != savedAutoLaunchPackage ||
            currentDelay != savedDelayDestroyTime ||
            bgChanged ||
            dpiChanged
    }

    private fun showValidationMessage(message: String, success: Boolean) {
        val color = if (success) {
            getColor(android.R.color.holo_green_dark)
        } else {
            MaterialColors.getColor(baseBinding.tvPackageValidation, android.R.attr.colorError)
        }
        baseBinding.tvPackageValidation.visibility = View.VISIBLE
        baseBinding.tvPackageValidation.text = message
        baseBinding.tvPackageValidation.setTextColor(color)
    }

    private fun hideValidationMessage() {
        baseBinding.tvPackageValidation.visibility = View.GONE
    }

    private fun applyLaunchPackageValidState() {
        val successColor = getColor(android.R.color.holo_green_dark)
        baseBinding.tilLauncherPackage.endIconMode = TextInputLayout.END_ICON_CUSTOM
        baseBinding.tilLauncherPackage.endIconDrawable = AppCompatResources.getDrawable(this, R.drawable.ic_round_check_circle_24)
        baseBinding.tilLauncherPackage.setEndIconTintList(ColorStateList.valueOf(successColor))
        baseBinding.tilLauncherPackage.boxStrokeColor = successColor
    }

    private fun clearLaunchPackageValidState() {
        baseBinding.tilLauncherPackage.endIconMode = TextInputLayout.END_ICON_DROPDOWN_MENU
        if (baseBinding.tilLauncherPackage.error.isNullOrBlank()) {
            baseBinding.tilLauncherPackage.boxStrokeColor =
                MaterialColors.getColor(baseBinding.tilLauncherPackage, com.google.android.material.R.attr.colorOutline)
        }
    }
}
