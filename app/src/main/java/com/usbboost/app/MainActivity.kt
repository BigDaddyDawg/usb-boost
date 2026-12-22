package com.usbboost.app

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.slider.Slider
import com.usbboost.app.databinding.ActivityMainBinding
import java.io.File
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {
    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: BoostPrefs
    private var pendingEnable = false
    private var suppressEq = false
    private var suppressPower = false
    private var suppressSource = false
    private var pendingUpdate: UpdateInfo? = null
    private var resumeInstallAfterPermission = false
    private val io = Executors.newSingleThreadExecutor()
    private val refreshHandler = Handler(Looper.getMainLooper())
    private val refreshRunnable = object : Runnable {
        override fun run() {
            if (isFinishing) return
            refreshStatus()
            syncToggle()
            refreshHandler.postDelayed(this, STATUS_POLL_MS)
        }
    }

    private val notificationPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (!pendingEnable) return@registerForActivityResult
        pendingEnable = false
        if (granted) {
            applyBoostOn()
        } else {
            setSwitchChecked(false)
            syncToggle()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        prefs = BoostPrefs(this)
        prefs.applyOutOfBoxDefaults()
        OutputWatcher.start(this)
        bindUi()
        if (intent.getBooleanExtra(EXTRA_ENABLE, false)) {
            setBoostEnabled(true)
        }
        handleInstallResult(intent)
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(EXTRA_ENABLE, false)) {
            setBoostEnabled(true)
        }
        handleInstallResult(intent)
    }

    override fun onResume() {
        super.onResume()
        if (resumeInstallAfterPermission && pendingUpdate != null &&
            !AppUpdater.needsInstallPermission(this)
        ) {
            resumeInstallAfterPermission = false
            installUpdate(pendingUpdate!!)
        }
        val settings = prefs.load()
        if (settings.enabled || settings.autoOnUsb) {
            runCatching { BoostEngine.start(this) }
            BoostService.startSafely(this)
        }
        loadControls(prefs.load())
        refreshStatus()
        syncToggle()
        refreshHandler.removeCallbacks(refreshRunnable)
        refreshHandler.post(refreshRunnable)
    }

    override fun onPause() {
        refreshHandler.removeCallbacks(refreshRunnable)
        super.onPause()
    }

    private fun bindUi() {
        loadControls(prefs.load())
        syncToggle()

        binding.switchEnabled.setOnCheckedChangeListener { _, checked ->
            if (suppressPower) return@setOnCheckedChangeListener
            setBoostEnabled(checked)
        }
        binding.buttonLockOn.setOnClickListener { MediaNudge.lockOn(this) }
        binding.buttonUpdate.setOnClickListener { onUpdateClicked() }
        binding.buttonTone.setOnClickListener { toggleSection(binding.layoutTone, binding.iconTone) }
        binding.buttonMore.setOnClickListener { toggleSection(binding.layoutMore, binding.iconMore) }

        binding.switchAutoCar.setOnCheckedChangeListener { _, _ -> persistAndApply() }
        binding.switchAutoUsb.setOnCheckedChangeListener { _, checked ->
            persistAndApply()
            if (checked) BoostService.startSafely(this)
        }

        binding.chipsSource.setOnCheckedStateChangeListener { _, _ ->
            if (suppressSource) return@setOnCheckedStateChangeListener
            prefs.setSource(selectedSource())
            persistAndApply()
        }

        bindBoostSlider()
        bindEqSlider(binding.sliderEqBass) { eq, v -> eq.copy(bass = v) }
        bindEqSlider(binding.sliderEqLowMid) { eq, v -> eq.copy(lowMid = v) }
        bindEqSlider(binding.sliderEqMid) { eq, v -> eq.copy(mid = v) }
        bindEqSlider(binding.sliderEqPresence) { eq, v -> eq.copy(presence = v) }
        bindEqSlider(binding.sliderEqTreble) { eq, v -> eq.copy(treble = v) }

        binding.chipsPreset.setOnCheckedStateChangeListener { _, _ ->
            if (suppressEq) return@setOnCheckedStateChangeListener
            val preset = selectedPreset()
            val eq = if (preset == SoundPreset.CUSTOM) currentEqFromSliders() else EqShapes.forPreset(preset)
            suppressEq = true
            applyEqToSliders(eq)
            suppressEq = false
            if (preset == SoundPreset.CUSTOM) {
                setSectionOpen(binding.layoutTone, binding.iconTone, true)
            }
            persistAndApply(preset = preset, eq = eq)
        }
    }

    private fun bindBoostSlider() {
        binding.sliderBoost.addOnChangeListener { _, _, fromUser ->
            if (!fromUser) return@addOnChangeListener
            persistAndApply()
        }
    }

    private fun bindEqSlider(slider: Slider, update: (EqBands, Int) -> EqBands) {
        slider.addOnChangeListener { _, value, fromUser ->
            if (!fromUser || suppressEq) return@addOnChangeListener
            suppressEq = true
            binding.chipCustom.isChecked = true
            suppressEq = false
            setSectionOpen(binding.layoutTone, binding.iconTone, true)
            persistAndApply(preset = SoundPreset.CUSTOM, eq = update(currentEqFromSliders(), value.toInt()))
        }
    }

    private fun loadControls(settings: BoostSettings) {
        suppressEq = true
        if (!pendingEnable) {
            setSwitchChecked(settings.enabled)
        }
        binding.switchAutoCar.isChecked = settings.autoCarMode
        binding.switchAutoUsb.isChecked = settings.autoOnUsb
        binding.sliderBoost.value = settings.boostPercent.toFloat()
        val eq = settings.resolvedEq()
        applyEqToSliders(eq)
        when (settings.preset) {
            SoundPreset.FLAT -> binding.chipFlat.isChecked = true
            SoundPreset.PODCAST -> binding.chipPodcast.isChecked = true
            SoundPreset.ROCK -> binding.chipRock.isChecked = true
            SoundPreset.COUNTRY -> binding.chipCountry.isChecked = true
            SoundPreset.CLARITY -> binding.chipClarity.isChecked = true
            SoundPreset.CUSTOM -> binding.chipCustom.isChecked = true
        }
        suppressEq = false
        if (settings.preset == SoundPreset.CUSTOM) {
            setSectionOpen(binding.layoutTone, binding.iconTone, true)
        }
        updateValueLabels(settings.copy(eq = eq))
    }

    private fun applyEqToSliders(eq: EqBands) {
        binding.sliderEqBass.value = eq.bass.toFloat()
        binding.sliderEqLowMid.value = eq.lowMid.toFloat()
        binding.sliderEqMid.value = eq.mid.toFloat()
        binding.sliderEqPresence.value = eq.presence.toFloat()
        binding.sliderEqTreble.value = eq.treble.toFloat()
        updateEqLabels(eq)
    }

    private fun currentEqFromSliders(): EqBands = EqBands(
        bass = binding.sliderEqBass.value.toInt(),
        lowMid = binding.sliderEqLowMid.value.toInt(),
        mid = binding.sliderEqMid.value.toInt(),
        presence = binding.sliderEqPresence.value.toInt(),
        treble = binding.sliderEqTreble.value.toInt()
    ).coerced()

    private fun selectedPreset(): SoundPreset = when (binding.chipsPreset.checkedChipId) {
        R.id.chipPodcast -> SoundPreset.PODCAST
        R.id.chipRock -> SoundPreset.ROCK
        R.id.chipCountry -> SoundPreset.COUNTRY
        R.id.chipClarity -> SoundPreset.CLARITY
        R.id.chipCustom -> SoundPreset.CUSTOM
        else -> SoundPreset.FLAT
    }

    private fun selectedSource(): MusicSource = when (binding.chipsSource.checkedChipId) {
        R.id.chipYouTubeMusic -> MusicSource.YOUTUBE_MUSIC
        R.id.chipYouTube -> MusicSource.YOUTUBE
        else -> MusicSource.SPOTIFY
    }

    /** The source also changes on its own when Spotify or YouTube Music starts playing. */
    private fun syncSource(source: MusicSource) {
        if (selectedSource() == source && binding.chipsSource.checkedChipId != View.NO_ID) return
        suppressSource = true
        when (source) {
            MusicSource.SPOTIFY -> binding.chipSpotify.isChecked = true
            MusicSource.YOUTUBE_MUSIC -> binding.chipYouTubeMusic.isChecked = true
            MusicSource.YOUTUBE -> binding.chipYouTube.isChecked = true
        }
        suppressSource = false
    }

    private fun persistAndApply(
        preset: SoundPreset = selectedPreset(),
        eq: EqBands = currentEqFromSliders()
    ) {
        val car = OutputWatcher.carActive(this)
        val updated = currentSettings(preset, eq).writeBack(car)
        prefs.save(updated)
        updateValueLabels(updated)
        if (updated.enabled || updated.autoOnUsb) {
            runCatching { BoostEngine.start(this) }
            BoostService.startSafely(this)
        }
        refreshStatus()
        syncToggle()
    }

    private fun setBoostEnabled(enabled: Boolean) {
        if (enabled) {
            if (needsNotificationPermission()) {
                pendingEnable = true
                notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                return
            }
            applyBoostOn()
        } else {
            val car = OutputWatcher.carActive(this)
            val updated = currentSettings().copy(enabled = false).writeBack(car)
            prefs.save(updated)
            setSwitchChecked(false)
            if (updated.autoOnUsb) {
                BoostEngine.stop()
                BoostService.startSafely(this)
            } else {
                BoostService.stop(this)
            }
            syncToggle()
            refreshStatus()
        }
    }

    private fun applyBoostOn() {
        val car = OutputWatcher.carActive(this)
        val updated = currentSettings().copy(enabled = true).writeBack(car)
        prefs.save(updated)
        setSwitchChecked(true)
        runCatching { BoostEngine.start(this) }
        BoostService.startSafely(this)
        syncToggle()
        refreshStatus()
    }

    private fun needsNotificationPermission(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        return ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
    }

    private fun syncToggle() {
        val settings = prefs.load()
        syncSource(settings.source)
        val followsPlayer = OutputMonitor.hasDumpPermission(this)
        binding.chipsSource.visibility = if (followsPlayer) View.GONE else View.VISIBLE
        binding.textSourceHint.text =
            getString(if (followsPlayer) R.string.source_hint_auto else R.string.source_hint)
        val attach = BoostEngine.currentStatus()
        val car = OutputWatcher.carActive(this)
        val applying = BoostLogic.shouldApplyEffects(settings.enabled, settings.autoCarMode, car)
        if (!pendingEnable) {
            setSwitchChecked(settings.enabled)
        }
        val live = settings.enabled && applying && attach.lockedOn
        val waiting = settings.enabled && !live
        binding.textPowerStatus.text = when {
            !settings.enabled -> getString(R.string.boost_is_off)
            !applying -> getString(R.string.boost_waiting_car)
            live -> getString(R.string.boost_is_on)
            else -> getString(R.string.boost_searching)
        }
        binding.textPowerStatus.setTextColor(
            ContextCompat.getColor(
                this,
                when {
                    live -> R.color.text_on_lime
                    waiting -> R.color.amber
                    else -> R.color.text_muted
                }
            )
        )
        binding.textPowerStatus.setBackgroundResource(
            when {
                live -> R.drawable.bg_pill_on
                waiting -> R.drawable.bg_pill_wait
                else -> R.drawable.bg_pill
            }
        )
        binding.heroCard.setBackgroundResource(
            when {
                live -> R.drawable.bg_hero_on
                waiting -> R.drawable.bg_hero_wait
                else -> R.drawable.bg_hero_off
            }
        )
        binding.textBoostValue.setTextColor(
            ContextCompat.getColor(this, if (live) R.color.lime else R.color.text)
        )
        binding.buttonLockOn.visibility =
            if (settings.enabled && applying && !attach.lockedOn && !needsLaptopSetup(settings)) {
                View.VISIBLE
            } else {
                View.GONE
            }
    }

    /** Pausing and playing cannot help YouTube: it never announces its session. */
    private fun needsLaptopSetup(settings: BoostSettings): Boolean =
        settings.source == MusicSource.YOUTUBE && !OutputMonitor.hasDumpPermission(this)

    private fun setSwitchChecked(checked: Boolean) {
        if (binding.switchEnabled.isChecked == checked) return
        suppressPower = true
        binding.switchEnabled.isChecked = checked
        suppressPower = false
    }

    private fun toggleSection(section: View, icon: View) {
        setSectionOpen(section, icon, section.visibility != View.VISIBLE)
    }

    private fun setSectionOpen(section: View, icon: View, open: Boolean) {
        section.visibility = if (open) View.VISIBLE else View.GONE
        icon.animate().cancel()
        icon.rotation = if (open) 180f else 0f
    }

    private fun refreshStatus() {
        val output = OutputMonitor.current(this)
        val settings = prefs.load()
        val attach = BoostEngine.currentStatus()
        val car = OutputWatcher.carActive(this)
        val applying = BoostLogic.shouldApplyEffects(settings.enabled, settings.autoCarMode, car)
        binding.textOutput.text = getString(R.string.output_label, output.label)
        binding.textProfile.text = getString(if (car) R.string.profile_car else R.string.profile_home)
        binding.textHint.text = when {
            !settings.enabled -> getString(R.string.hint_off)
            !applying -> getString(R.string.hint_waiting_car)
            !attach.lockedOn && needsLaptopSetup(settings) -> getString(R.string.hint_youtube)
            attach.lockedOn && (output.kind == OutputKind.USB || car) -> getString(R.string.hint_usb)
            attach.lockedOn && output.kind == OutputKind.BLUETOOTH -> getString(R.string.hint_bluetooth)
            attach.lockedOn -> getString(R.string.hint_phone_boosting)
            attach.musicPlaying || SessionTracker.musicPlaying(this) -> getString(R.string.hint_pause_play)
            else -> getString(R.string.hint_need_music)
        }
    }

    private fun currentSettings(
        preset: SoundPreset = selectedPreset(),
        eq: EqBands = currentEqFromSliders()
    ): BoostSettings {
        val stored = prefs.load()
        return stored.copy(
            enabled = binding.switchEnabled.isChecked,
            autoCarMode = binding.switchAutoCar.isChecked,
            autoOnUsb = binding.switchAutoUsb.isChecked,
            boostPercent = binding.sliderBoost.value.toInt(),
            preset = preset,
            eq = if (preset == SoundPreset.CUSTOM) eq else EqShapes.forPreset(preset),
            legacyMode = true,
            startOnBoot = true
        )
    }

    private fun updateValueLabels(settings: BoostSettings) {
        binding.textBoostValue.text = getString(
            R.string.boost_value,
            settings.appliedDecibels(OutputWatcher.carActive(this))
        )
        updateEqLabels(settings.resolvedEq())
    }

    private fun updateEqLabels(eq: EqBands) {
        fun label(view: TextView, name: Int, db: Int) {
            val shown = if (db > 0) "+$db" else "$db"
            view.text = getString(R.string.eq_db, getString(name), shown)
        }
        label(binding.textEqBass, R.string.eq_bass, eq.bass)
        label(binding.textEqLowMid, R.string.eq_low_mid, eq.lowMid)
        label(binding.textEqMid, R.string.eq_mid, eq.mid)
        label(binding.textEqPresence, R.string.eq_presence, eq.presence)
        label(binding.textEqTreble, R.string.eq_treble, eq.treble)
    }

    private fun onUpdateClicked() {
        val pending = pendingUpdate
        if (pending != null) {
            installUpdate(pending)
            return
        }
        binding.textUpdate.text = getString(R.string.update_checking)
        io.execute {
            val result = AppUpdater.check(BuildConfig.VERSION_CODE)
            runOnUiThread {
                when (result) {
                    is UpdateCheck.UpToDate ->
                        binding.textUpdate.text = getString(R.string.update_none)
                    is UpdateCheck.Failed ->
                        binding.textUpdate.text = getString(R.string.update_check_failed)
                    is UpdateCheck.Available -> {
                        pendingUpdate = result.info
                        binding.textUpdate.text = getString(R.string.update_found, result.info.versionName)
                        binding.buttonUpdate.text = getString(R.string.update_found, result.info.versionName)
                    }
                }
            }
        }
    }

    private fun installUpdate(info: UpdateInfo) {
        if (AppUpdater.needsInstallPermission(this)) {
            resumeInstallAfterPermission = true
            startActivity(AppUpdater.installPermissionIntent(this))
            binding.textUpdate.text = getString(R.string.update_allow_install)
            return
        }
        binding.textUpdate.text = getString(R.string.update_downloading)
        io.execute {
            runCatching {
                val apk = File(cacheDir, "usb-boost-update.apk")
                AppUpdater.download(AppUpdater.apkUrls(info), apk)
                apk
            }.onSuccess { apk ->
                runOnUiThread { startInstall(info, apk) }
            }.onFailure {
                runOnUiThread { binding.textUpdate.text = getString(R.string.update_download_failed) }
            }
        }
    }

    private fun startInstall(info: UpdateInfo, apk: File) {
        if (AppUpdater.signaturesMatch(this, apk) == false) {
            AppUpdater.copyToDownloads(this, apk, info.versionName)
            binding.textUpdate.text = getString(R.string.update_signature)
            return
        }
        runCatching { AppUpdater.install(this, apk) }
            .onFailure {
                AppUpdater.copyToDownloads(this, apk, info.versionName)
                binding.textUpdate.text = getString(R.string.update_install_failed)
            }
    }

    private fun handleInstallResult(intent: android.content.Intent) {
        AppUpdater.pendingUserAction(intent)?.let { confirm ->
            confirm.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { startActivity(confirm) }
            return
        }
        AppUpdater.handleInstallResult(intent)?.let { message ->
            if (message == AppUpdater.SIGNATURE_MESSAGE) {
                pendingUpdate?.let { info ->
                    val apk = File(cacheDir, "usb-boost-update.apk")
                    if (apk.exists()) AppUpdater.copyToDownloads(this, apk, info.versionName)
                }
                binding.textUpdate.text = getString(R.string.update_signature)
            } else {
                binding.textUpdate.text = getString(R.string.update_install_failed)
            }
        }
    }

    companion object {
        const val EXTRA_ENABLE = "enable"
        private const val STATUS_POLL_MS = 1000L
    }
}
