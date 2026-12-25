package com.qingyu.aichat.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.qingyu.aichat.data.StoredImage
import com.qingyu.aichat.databinding.ItemPendingImageBinding

/** 输入栏上方待发送图片的横向缩略图列表。 */
class AttachmentAdapter(private val callbacks: Callbacks) : RecyclerView.Adapter<AttachmentAdapter.Holder>() {

    interface Callbacks {
        fun onRemove(index: Int)
        fun onPreview(index: Int)
    }

    private val images = ArrayList<StoredImage>()

    fun submit(newImages: List<StoredImage>) {
        images.clear()
        images.addAll(newImages)
        notifyDataSetChanged()
    }

    override fun getItemCount(): Int = images.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        return Holder(ItemPendingImageBinding.inflate(LayoutInflater.from(parent.context), parent, false))
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        holder.bind(images[position])
    }

    inner class Holder(private val binding: ItemPendingImageBinding) : RecyclerView.ViewHolder(binding.root) {
        fun bind(image: StoredImage) {
            val size = binding.root.layoutParams?.width?.takeIf { it > 0 }
                ?: (binding.root.resources.displayMetrics.density * 56f).toInt()
            ImageLoader.load(binding.pendingImage, image.path, size, size)
            binding.pendingImage.setOnClickListener {
                val position = bindingAdapterPosition
                if (position != RecyclerView.NO_POSITION) callbacks.onPreview(position)
            }
            binding.pendingRemove.setOnClickListener {
                val position = bindingAdapterPosition
                if (position != RecyclerView.NO_POSITION) callbacks.onRemove(position)
            }
        }
    }
}
