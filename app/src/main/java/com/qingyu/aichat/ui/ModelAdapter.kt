package com.qingyu.aichat.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import com.qingyu.aichat.R
import com.qingyu.aichat.databinding.ItemModelBinding
import com.qingyu.aichat.net.ModelInfo
import java.util.Locale

/** 模型选择弹窗中的模型列表。 */
class ModelAdapter(private val onPick: (ModelInfo) -> Unit) : RecyclerView.Adapter<ModelAdapter.Holder>() {

    private var models: List<ModelInfo> = emptyList()
    private var selectedId: String = ""

    fun submit(newModels: List<ModelInfo>, selectedId: String) {
        this.models = newModels
        this.selectedId = selectedId
        notifyDataSetChanged()
    }

    override fun getItemCount(): Int = models.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        return Holder(ItemModelBinding.inflate(LayoutInflater.from(parent.context), parent, false))
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        holder.bind(models[position])
    }

    inner class Holder(private val binding: ItemModelBinding) : RecyclerView.ViewHolder(binding.root) {
        fun bind(model: ModelInfo) {
            val context = binding.root.context
            val current = model.id == selectedId
            binding.root.isSelected = current
            binding.modelName.text = model.name.trim().ifEmpty { model.id }
            binding.modelTagCurrent.isVisible = current
            binding.modelTagVision.isVisible = model.supportsVision
            binding.modelTagReasoning.isVisible = model.reasoning
            binding.modelTagFree.isVisible = model.isFree
            binding.modelCheck.isVisible = current
            binding.modelMeta.text = buildMeta(model)
            binding.modelCheck.contentDescription = context.getString(R.string.model_tag_current)
            binding.root.setOnClickListener { onPick(model) }
        }

        private fun buildMeta(model: ModelInfo): String {
            val context = binding.root.context
            val parts = ArrayList<String>()
            parts.add(
                when {
                    model.isFree -> context.getString(R.string.model_meta_usage_free)
                    model.monthlyUsageUsd != null -> context.getString(R.string.model_meta_usage, model.monthlyUsageUsd)
                    else -> context.getString(R.string.model_meta_usage_unknown)
                }
            )
            val limit = model.contextLimit
            if (limit != null && limit > 0) {
                parts.add(context.getString(R.string.model_meta_context, formatContext(limit)))
            }
            return parts.joinToString(" · ")
        }

        private fun formatContext(limit: Int): String {
            return when {
                limit >= 1_000_000 -> {
                    val millions = limit / 1_000_000.0
                    if (millions == millions.toLong().toDouble()) "${millions.toLong()}M" else String.format(Locale.US, "%.1fM", millions)
                }
                limit >= 1_000 -> {
                    val thousands = limit / 1_000.0
                    if (thousands == thousands.toLong().toDouble()) "${thousands.toLong()}K" else String.format(Locale.US, "%.1fK", thousands)
                }
                else -> limit.toString()
            }
        }
    }
}
