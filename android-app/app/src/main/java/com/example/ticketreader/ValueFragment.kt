package com.example.ticketreader

import android.content.res.ColorStateList
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridLayout
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.navigation.fragment.findNavController
import com.example.ticketreader.databinding.FragmentValueBinding
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.util.Locale

class ValueFragment : Fragment() {

    private var _binding: FragmentValueBinding? = null
    private val binding get() = _binding!!

    private val viewModel: ScanViewModel by activityViewModels()

    private var countedNumber: String? = null

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentValueBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        applyInsets()
        binding.toolbar.setNavigationOnClickListener {
            viewModel.pendingScan = null
            findNavController().navigateUp()
        }

        val scan = viewModel.pendingScan
        if (scan == null) {
            findNavController().navigateUp()
            return
        }

        countedNumber = scan.countedNumber
        binding.ticketCrop.setImageBitmap(scan.crop)
        binding.readText.text = scan.readNumber?.let { "Read $it" } ?: "Read —"

        buildValueButtons(SettingsRepository(requireContext()).load().ticketValues)
        renderNumber()
        updateTally()

        binding.editNumberButton.setOnClickListener { showEditDialog() }
        if (countedNumber.isNullOrBlank()) {
            showEditDialog()
        }
    }

    private fun applyInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(binding.root)
    }

    private fun buildValueButtons(values: List<Int>) {
        val density = resources.displayMetrics.density
        val height = (72 * density).toInt()
        val margin = (4 * density).toInt()
        val stroke = (1.5f * density).toInt()
        val radius = (16 * density).toInt()

        binding.valueGrid.removeAllViews()
        values.forEach { value ->
            val button = MaterialButton(requireContext()).apply {
                text = "\$$value"
                textSize = 26f
                isAllCaps = false
                setTextColor(ContextCompat.getColor(context, R.color.text_primary))
                backgroundTintList = ColorStateList.valueOf(
                    ContextCompat.getColor(context, R.color.surface_dark_2)
                )
                strokeColor = ColorStateList.valueOf(
                    ContextCompat.getColor(context, R.color.brand_blue)
                )
                strokeWidth = stroke
                cornerRadius = radius
                insetTop = 0
                insetBottom = 0
                minWidth = 0
                minimumWidth = 0
                setOnClickListener { confirmValue(value) }
            }
            val params = GridLayout.LayoutParams().apply {
                width = 0
                this.height = height
                columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
                setMargins(margin, margin, margin, margin)
            }
            binding.valueGrid.addView(button, params)
        }
    }

    private fun renderNumber() {
        val number = countedNumber
        binding.numberText.text = if (number.isNullOrBlank()) "#—" else "#$number"

        val enabled = !number.isNullOrBlank()
        for (i in 0 until binding.valueGrid.childCount) {
            val child = binding.valueGrid.getChildAt(i)
            child.isEnabled = enabled
            child.alpha = if (enabled) 1f else 0.4f
        }
    }

    private fun showEditDialog() {
        val density = resources.displayMetrics.density
        val input = EditText(requireContext()).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            textSize = 30f
            gravity = Gravity.CENTER
            hint = "Ticket number"
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            setHintTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            setText(countedNumber ?: "")
            setSelection(text.length)
        }
        val container = FrameLayout(requireContext()).apply {
            val horizontal = (24 * density).toInt()
            val top = (8 * density).toInt()
            setPadding(horizontal, top, horizontal, 0)
            addView(
                input,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }

        val dialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle("Ticket number")
            .setView(container)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok, null)
            .create()

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val number = input.text?.toString()?.trim().orEmpty()
                if (!number.matches(Regex("\\d{1,8}"))) {
                    input.error = "Enter the number"
                    return@setOnClickListener
                }
                countedNumber = number
                renderNumber()
                dialog.dismiss()
            }
        }

        dialog.show()
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        input.requestFocus()
    }

    private fun confirmValue(value: Int) {
        val number = countedNumber?.takeIf { it.isNotBlank() } ?: return
        val scan = viewModel.pendingScan
        val photoPath = scan?.crop?.let { viewModel.tally.savePhoto(it) }
        viewModel.lastAdded = viewModel.tally.add(number, value, photoPath)
        viewModel.pendingScan = null
        findNavController().popBackStack()
    }

    private fun updateTally() {
        val count = viewModel.tally.count()
        val total = viewModel.tally.rollTotal()
        val countText = resources.getQuantityString(R.plurals.ticket_count, count, count)
        binding.tallyTotal.text =
            "$countText · \$" + String.format(Locale.US, "%,d", total)
    }

    override fun onDestroyView() {
        _binding = null
        super.onDestroyView()
    }
}
