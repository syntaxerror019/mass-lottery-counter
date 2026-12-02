package com.example.ticketreader

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AlertDialog
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.Fragment
import androidx.navigation.fragment.findNavController
import com.example.ticketreader.databinding.DialogTicketValuesBinding
import com.example.ticketreader.databinding.FragmentSettingsBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlin.math.roundToInt

class SettingsFragment : Fragment() {

    private var _binding: FragmentSettingsBinding? = null
    private val binding get() = _binding!!

    private lateinit var repository: SettingsRepository
    private var current = AppSettings()
    private var bindingValues = false

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentSettingsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        repository = SettingsRepository(requireContext())
        current = repository.load()

        applyInsets()
        binding.toolbar.setNavigationOnClickListener { findNavController().navigateUp() }
        binding.toolbar.inflateMenu(R.menu.menu_settings)
        binding.toolbar.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_help -> {
                    findNavController().navigate(R.id.action_settings_to_about)
                    true
                }
                else -> false
            }
        }

        populate()
        wireListeners()
    }

    private fun applyInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(binding.root)
    }

    private fun populate() {
        bindingValues = true

        binding.modelToggle.check(
            when (current.modelSize) {
                416 -> R.id.btnBalanced
                640 -> R.id.btnAccurate
                else -> R.id.btnFast
            }
        )
        binding.accelToggle.check(
            when (current.acceleration) {
                Acceleration.NNAPI -> R.id.btnNnapi
                Acceleration.CPU -> R.id.btnCpu
                Acceleration.AUTO -> R.id.btnAuto
            }
        )

        val snapped = ((current.confidence / 0.05f).roundToInt() * 0.05f).coerceIn(0.1f, 0.9f)
        binding.confidenceSlider.value = snapped
        binding.confidenceValue.text = "${(snapped * 100).roundToInt()}%"

        binding.statsSwitch.isChecked = current.showStats
        binding.keepOnSwitch.isChecked = current.keepScreenOn

        bindingValues = false
        updateDetails()
    }

    private fun wireListeners() {
        binding.modelToggle.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked || bindingValues) return@addOnButtonCheckedListener
            current = current.copy(
                modelSize = when (checkedId) {
                    R.id.btnBalanced -> 416
                    R.id.btnAccurate -> 640
                    else -> 320
                }
            )
            persist()
        }

        binding.accelToggle.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked || bindingValues) return@addOnButtonCheckedListener
            current = current.copy(
                acceleration = when (checkedId) {
                    R.id.btnNnapi -> Acceleration.NNAPI
                    R.id.btnCpu -> Acceleration.CPU
                    else -> Acceleration.AUTO
                }
            )
            persist()
        }

        binding.confidenceSlider.addOnChangeListener { _, value, fromUser ->
            if (!fromUser) return@addOnChangeListener
            current = current.copy(confidence = value)
            binding.confidenceValue.text = "${(value * 100).roundToInt()}%"
            persist()
        }

        binding.statsSwitch.setOnCheckedChangeListener { _, checked ->
            if (bindingValues) return@setOnCheckedChangeListener
            current = current.copy(showStats = checked)
            persist()
        }

        binding.keepOnSwitch.setOnCheckedChangeListener { _, checked ->
            if (bindingValues) return@setOnCheckedChangeListener
            current = current.copy(keepScreenOn = checked)
            persist()
        }

        binding.editValuesButton.setOnClickListener { showTicketValuesDialog() }
    }

    private fun showTicketValuesDialog() {
        val dialogBinding = DialogTicketValuesBinding.inflate(layoutInflater)
        dialogBinding.valueInput.setText(current.ticketValues.joinToString(","))

        val dialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle("Ticket values")
            .setView(dialogBinding.root)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok, null)
            .create()

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val parsed = SettingsRepository.parseTicketValues(
                    dialogBinding.valueInput.text?.toString()
                )
                if (parsed == null) {
                    dialogBinding.valueInputLayout.error = "Use whole numbers, e.g. 1,2,5"
                    return@setOnClickListener
                }
                dialogBinding.valueInputLayout.error = null
                current = current.copy(ticketValues = parsed)
                persist()
                dialog.dismiss()
            }
        }
        dialog.show()
    }

    private fun persist() {
        repository.save(current)
        updateDetails()
    }

    private fun updateDetails() {
        binding.modelDetail.text = when (current.modelSize) {
            416 -> "Balanced · 416 px FP32 — more reach, moderate speed"
            640 -> "Accurate · 640 px FP32 — best accuracy, slowest"
            else -> "Fast · 320 px INT8 — highest frame rate (~15 fps), accuracy close to FP32"
        }

        binding.accelDetail.text = when (current.acceleration) {
            Acceleration.NNAPI -> "NNAPI — experimental; only fast on phones with a real NPU driver, often slower than Auto"
            Acceleration.CPU -> "CPU only — most compatible, no acceleration"
            Acceleration.AUTO -> "Auto — XNNPACK CPU acceleration (recommended)"
        }

        binding.valuesSummary.text = current.ticketValues.joinToString(" · ") { "$$it" }
    }

    override fun onDestroyView() {
        _binding = null
        super.onDestroyView()
    }
}
