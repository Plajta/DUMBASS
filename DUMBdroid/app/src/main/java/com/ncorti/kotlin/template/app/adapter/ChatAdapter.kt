package com.ncorti.kotlin.template.app.adapter

import android.graphics.Color
import android.graphics.Typeface
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.ncorti.kotlin.template.app.R
import com.ncorti.kotlin.template.app.db.Message
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class ChatAdapter(private var mySenderId: String) : ListAdapter<Message, RecyclerView.ViewHolder>(AudioDiffCallback()) {

    fun updateSenderId(newId: String) {
        mySenderId = newId
        notifyDataSetChanged()
    }
    
    var myNickname: String = ""

    companion object {
        private const val VIEW_TYPE_ME = 1
        private const val VIEW_TYPE_OTHER = 2

        /** Check if the string is only emoji (1-3 emoji, no other text) */
        fun isEmojiOnly(text: String): Boolean {
            val trimmed = text.trim()
            if (trimmed.isEmpty() || trimmed.length > 20) return false
            // Count codepoints that are emoji
            val codePoints = trimmed.codePoints().toArray()
            if (codePoints.size > 3) return false
            return codePoints.all { cp ->
                Character.getType(cp) == Character.OTHER_SYMBOL.toInt() ||
                Character.getType(cp) == Character.SURROGATE.toInt() ||
                (cp in 0x1F600..0x1FAFF) || // Emoticons, symbols, etc.
                (cp in 0x2600..0x27BF) ||    // Misc symbols
                (cp in 0x2300..0x23FF) ||     // Misc technical
                (cp in 0xFE00..0xFE0F) ||    // Variation selectors
                (cp in 0x200D..0x200D) ||     // ZWJ
                (cp in 0xE0020..0xE007F) ||  // Tags
                (cp == 0x20E3) ||             // Combining enclosing keycap
                (cp in 0x1F1E0..0x1F1FF) ||  // Regional indicators (flags)
                (cp in 0x1F900..0x1F9FF) ||  // Supplemental symbols
                (cp in 0x1FA00..0x1FA6F) ||  // Chess symbols
                (cp in 0x1FA70..0x1FAFF) ||  // Symbols extended-A
                (cp in 0x231A..0x231B) ||    // Watch, hourglass
                (cp in 0x2934..0x2935) ||    // Arrows
                (cp in 0x25AA..0x25AB) ||    // Squares
                (cp in 0x25FB..0x25FE) ||    // Squares
                (cp in 0x2B05..0x2B07) ||    // Arrows
                (cp in 0x2B1B..0x2B1C) ||    // Squares
                (cp == 0x2B50) ||             // Star
                (cp == 0x2B55) ||             // Circle
                (cp == 0x3030) ||             // Wavy dash
                (cp == 0x303D) ||             // Part alternation mark
                (cp == 0x3297) ||             // Circled ideograph congratulation
                (cp == 0x3299) ||             // Circled ideograph secret
                (cp in 0xA9..0xAE)            // © ®
            }
        }
    }

    override fun getItemViewType(position: Int): Int {
        val message = getItem(position)
        return if (message.senderId == mySenderId) VIEW_TYPE_ME else VIEW_TYPE_OTHER
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return if (viewType == VIEW_TYPE_ME) {
            val view = inflater.inflate(R.layout.item_message_me, parent, false)
            MeViewHolder(view)
        } else {
            val view = inflater.inflate(R.layout.item_message_other, parent, false)
            OtherViewHolder(view)
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val message = getItem(position)
        if (holder is MeViewHolder) {
            holder.bind(message)
        } else if (holder is OtherViewHolder) {
            holder.bind(message, myNickname)
        }
    }

    class MeViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val textBody: TextView = itemView.findViewById(R.id.text_message_body)
        private val textTime: TextView = itemView.findViewById(R.id.text_message_time)
        private val bubble: LinearLayout = itemView.findViewById(R.id.bubble_container)

        fun bind(message: Message) {
            val bodyText = String(message.content)
            val timeText = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(message.timestamp))
            val emojiOnly = isEmojiOnly(bodyText) && !message.isUrgent

            if (emojiOnly) {
                textBody.text = bodyText
                textBody.textSize = 48f
                textBody.setTypeface(null, Typeface.NORMAL)
                textBody.setTextColor(Color.WHITE)
                bubble.setBackgroundColor(Color.TRANSPARENT)
                bubble.setPadding(0, 0, 0, 0)
                textTime.text = timeText
                textTime.setTextColor(Color.parseColor("#DDFFFFFF"))
            } else if (message.isUrgent) {
                textBody.text = "📌 $bodyText"
                textBody.textSize = 16f
                textBody.setTextColor(Color.parseColor("#FF4444"))
                textBody.setTypeface(null, Typeface.BOLD)
                textTime.text = "⚠️ URGENT · $timeText"
                textTime.setTextColor(Color.parseColor("#FF6666"))
                bubble.setBackgroundResource(R.drawable.bg_bubble_me)
                bubble.setPadding(36, 36, 36, 36)
            } else {
                textBody.text = bodyText
                textBody.textSize = 16f
                textBody.setTextColor(Color.WHITE)
                textBody.setTypeface(null, Typeface.NORMAL)
                textTime.text = timeText
                textTime.setTextColor(Color.parseColor("#DDFFFFFF"))
                bubble.setBackgroundResource(R.drawable.bg_bubble_me)
                bubble.setPadding(36, 36, 36, 36)
            }
        }
    }

    class OtherViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val textBody: TextView = itemView.findViewById(R.id.text_message_body)
        private val textTime: TextView = itemView.findViewById(R.id.text_message_time)
        private val textSender: TextView = itemView.findViewById(R.id.text_message_sender)
        private val bubble: LinearLayout = itemView.findViewById(R.id.bubble_container)

        fun bind(message: Message, myNickname: String) {
            val bodyText = String(message.content)
            val timeText = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(message.timestamp))
            textSender.text = message.displayName
            val emojiOnly = isEmojiOnly(bodyText) && !message.isUrgent

            if (emojiOnly) {
                textBody.text = bodyText
                textBody.textSize = 48f
                textBody.setTypeface(null, Typeface.NORMAL)
                textBody.setTextColor(Color.WHITE)
                bubble.setBackgroundColor(Color.TRANSPARENT)
                bubble.setPadding(0, 0, 0, 0)
                textTime.text = timeText
                textTime.setTextColor(Color.parseColor("#DDFFFFFF"))
                textSender.setTextColor(Color.parseColor("#B0B0B0"))
            } else if (message.isUrgent) {
                textBody.text = "📌 $bodyText"
                textBody.textSize = 16f
                textBody.setTextColor(Color.parseColor("#FF4444"))
                textBody.setTypeface(null, Typeface.BOLD)
                textTime.text = "⚠️ URGENT · $timeText"
                textTime.setTextColor(Color.parseColor("#FF6666"))
                textSender.setTextColor(Color.parseColor("#FF8888"))
                bubble.setBackgroundResource(R.drawable.bg_bubble_other)
                bubble.setPadding(36, 36, 36, 36)
            } else {
                bubble.setBackgroundResource(R.drawable.bg_bubble_other)
                bubble.setPadding(36, 36, 36, 36)
                val bgDrawable = bubble.background.mutate()

                // Check for mentions
                if (myNickname.isNotEmpty() && bodyText.contains("@$myNickname", true)) {
                    // 1. Bubble Background -> Dark Yellow
                    val darkYellow = Color.parseColor("#423600")
                    bgDrawable.setTint(darkYellow)

                    // 2. Tag Styling -> Darker/Lighter Accent
                    val spannable = android.text.SpannableString(bodyText)
                    val typedValue = android.util.TypedValue()
                    itemView.context.theme.resolveAttribute(android.R.attr.colorAccent, typedValue, true)
                    val accentColor = typedValue.data

                    // Calculate Colors
                    // Darker Background: Blend Accent with Black (30%)
                    val textBg = androidx.core.graphics.ColorUtils.blendARGB(accentColor, Color.BLACK, 0.3f)
                    // Lighter Text: Blend Accent with White (70%) - Very Light
                    val textFg = androidx.core.graphics.ColorUtils.blendARGB(accentColor, Color.WHITE, 0.7f)
                    
                    val mention = "@$myNickname"
                    var start = bodyText.indexOf(mention, ignoreCase = true)
                    while (start >= 0) {
                        val end = start + mention.length
                        spannable.setSpan(RoundedBackgroundSpan(textBg, textFg), start, end, android.text.Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                        start = bodyText.indexOf(mention, end, ignoreCase = true)
                    }
                    textBody.text = spannable
                } else {
                    bgDrawable.setTintList(null)
                    textBody.text = bodyText
                }
                
                textBody.textSize = 16f
                textBody.setTextColor(Color.WHITE)
                textBody.setTypeface(null, Typeface.NORMAL)
                textTime.text = timeText
                textTime.setTextColor(Color.parseColor("#DDFFFFFF"))
                textSender.setTextColor(Color.parseColor("#B0B0B0"))
            }
        }
    }



    class AudioDiffCallback : DiffUtil.ItemCallback<Message>() {
        override fun areItemsTheSame(oldItem: Message, newItem: Message): Boolean {
            return oldItem.id == newItem.id
        }

        override fun areContentsTheSame(oldItem: Message, newItem: Message): Boolean {
            return oldItem == newItem
        }
    }

    class RoundedBackgroundSpan(
        private val backgroundColor: Int,
        private val textColor: Int
    ) : android.text.style.ReplacementSpan() {
        override fun getSize(paint: android.graphics.Paint, text: CharSequence, start: Int, end: Int, fm: android.graphics.Paint.FontMetricsInt?): Int {
            if (fm != null) {
                val pfm = paint.fontMetricsInt
                fm.top = pfm.top
                fm.ascent = pfm.ascent
                fm.descent = pfm.descent
                fm.bottom = pfm.bottom
            }
            return (paint.measureText(text, start, end) + 32).toInt() // 16px padding each side
        }

        override fun draw(canvas: android.graphics.Canvas, text: CharSequence, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: android.graphics.Paint) {
            val originalColor = paint.color
            val width = paint.measureText(text, start, end) + 32
            
            // Draw Round Rect
            paint.color = backgroundColor
            val rect = android.graphics.RectF(x, top.toFloat(), x + width, bottom.toFloat())
            canvas.drawRoundRect(rect, 16f, 16f, paint)
            
            // Draw Text
            paint.color = textColor
            canvas.drawText(text, start, end, x + 16, y.toFloat(), paint)
            
            paint.color = originalColor
        }
    }
}
