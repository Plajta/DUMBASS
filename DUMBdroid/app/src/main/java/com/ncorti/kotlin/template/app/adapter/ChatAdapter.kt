package com.ncorti.kotlin.template.app.adapter

import android.graphics.Color
import android.graphics.Typeface
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.ncorti.kotlin.template.app.R
import com.ncorti.kotlin.template.app.db.Message
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class ChatAdapter(private val mySenderId: String) : ListAdapter<Message, RecyclerView.ViewHolder>(AudioDiffCallback()) {

    companion object {
        private const val VIEW_TYPE_ME = 1
        private const val VIEW_TYPE_OTHER = 2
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
            holder.bind(message)
        }
    }

    class MeViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val textBody: TextView = itemView.findViewById(R.id.text_message_body)
        private val textTime: TextView = itemView.findViewById(R.id.text_message_time)

        fun bind(message: Message) {
            val bodyText = String(message.content)
            val timeText = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(message.timestamp))
            
            if (message.isUrgent) {
                textBody.text = "📌 $bodyText"
                textBody.setTextColor(Color.parseColor("#FF4444"))
                textBody.setTypeface(null, Typeface.BOLD)
                textTime.text = "⚠️ URGENT · $timeText"
                textTime.setTextColor(Color.parseColor("#FF6666"))
            } else {
                textBody.text = bodyText
                textBody.setTextColor(Color.WHITE)
                textBody.setTypeface(null, Typeface.NORMAL)
                textTime.text = timeText
                textTime.setTextColor(Color.parseColor("#DDFFFFFF"))
            }
        }
    }

    class OtherViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val textBody: TextView = itemView.findViewById(R.id.text_message_body)
        private val textTime: TextView = itemView.findViewById(R.id.text_message_time)
        private val textSender: TextView = itemView.findViewById(R.id.text_message_sender)

        fun bind(message: Message) {
            val bodyText = String(message.content)
            val timeText = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(message.timestamp))
            textSender.text = message.senderId
            
            if (message.isUrgent) {
                textBody.text = "📌 $bodyText"
                textBody.setTextColor(Color.parseColor("#FF4444"))
                textBody.setTypeface(null, Typeface.BOLD)
                textTime.text = "⚠️ URGENT · $timeText"
                textTime.setTextColor(Color.parseColor("#FF6666"))
                textSender.setTextColor(Color.parseColor("#FF8888"))
            } else {
                textBody.text = bodyText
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
}
