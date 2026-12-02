package com.example.ticketreader

import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.navigation.fragment.findNavController
import com.example.ticketreader.databinding.FragmentReviewBinding
import com.example.ticketreader.databinding.ItemReviewTicketBinding
import java.text.NumberFormat
import java.util.Locale

class ReviewFragment : Fragment() {

    private var _binding: FragmentReviewBinding? = null
    private val binding get() = _binding!!

    private val viewModel: ScanViewModel by activityViewModels()
    private val groupedNumbers = NumberFormat.getIntegerInstance(Locale.US)
    private val thumbnails = ArrayList<Bitmap>()

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentReviewBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        applyInsets()
        binding.toolbar.setNavigationOnClickListener { findNavController().navigateUp() }
        binding.doneButton.setOnClickListener { findNavController().navigateUp() }
        render()
    }

    private fun applyInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(binding.root)
    }

    private fun render() {
        val entries = viewModel.tally.entries().asReversed()
        val count = entries.size
        val total = viewModel.tally.rollTotal()
        val countText = resources.getQuantityString(R.plurals.ticket_count, count, count)
        binding.summaryTotal.text = "\$${groupedNumbers.format(total)}"
        binding.summaryText.text = "$countText scanned"
        binding.emptyText.visibility = if (entries.isEmpty()) View.VISIBLE else View.GONE

        binding.reviewList.removeAllViews()
        entries.forEach { entry ->
            val item = ItemReviewTicketBinding.inflate(
                layoutInflater,
                binding.reviewList,
                false
            )
            item.numberText.text = "#${entry.number}"
            item.valueText.text = "\$${groupedNumbers.format(entry.value)}"

            val leftCount = entry.number.toLongOrNull()
            if (leftCount == null) {
                item.leftCountText.text = "Tickets left unavailable"
                item.leftValueText.text = "Value left unavailable"
            } else {
                val leftText = resources.getQuantityString(
                    R.plurals.ticket_count,
                    leftCount.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
                    leftCount
                )
                item.leftCountText.text = "$leftText left in roll"
                item.leftValueText.text =
                    "Value left in roll: \$${groupedNumbers.format(leftCount * entry.value)}"
            }

            val photo = entry.photoPath?.let { decodeThumbnail(it) }
            if (photo != null) {
                thumbnails.add(photo)
                item.ticketImage.setImageBitmap(photo)
                item.ticketImage.imageTintList = null
            } else {
                item.ticketImage.setImageResource(R.drawable.ic_ticket)
                item.ticketImage.imageTintList = ColorStateList.valueOf(
                    ContextCompat.getColor(requireContext(), R.color.text_secondary)
                )
                val padding = (22 * resources.displayMetrics.density).toInt()
                item.ticketImage.setPadding(padding, padding, padding, padding)
            }

            binding.reviewList.addView(item.root)
        }
    }

    private fun decodeThumbnail(path: String): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sample = 1
        while (bounds.outWidth / (sample * 2) >= 320 ||
            bounds.outHeight / (sample * 2) >= 320
        ) {
            sample *= 2
        }
        return BitmapFactory.decodeFile(
            path,
            BitmapFactory.Options().apply { inSampleSize = sample }
        )
    }

    override fun onDestroyView() {
        binding.reviewList.removeAllViews()
        thumbnails.forEach { it.recycle() }
        thumbnails.clear()
        _binding = null
        super.onDestroyView()
    }
}
