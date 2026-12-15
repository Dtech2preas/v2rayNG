package com.v2ray.ang.ui

import android.view.LayoutInflater
import android.view.Menu
import android.view.View
import android.view.ViewGroup
import android.widget.PopupMenu
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.v2ray.ang.R
import com.v2ray.ang.databinding.ItemServerPickerBinding
import com.v2ray.ang.dto.EConfigType
import com.v2ray.ang.dto.ProfileItem
import com.v2ray.ang.dto.ServersCache
import com.v2ray.ang.handler.MmkvManager
import java.util.Locale

internal fun ProfileItem.hasEditableServerAddress(): Boolean =
    configType != EConfigType.CUSTOM && configType != EConfigType.POLICYGROUP

class ServerPickerAdapter(
    private val onSelect: (String) -> Unit,
    private val onEditAddress: (String) -> Unit,
    private val onEditIdentity: (String) -> Unit,
    private val onRename: (String) -> Unit,
    private val onDelete: (String) -> Unit
) : RecyclerView.Adapter<ServerPickerAdapter.ServerViewHolder>() {
    private var allProfiles = emptyList<ServersCache>()
    private var visibleProfiles = emptyList<ServersCache>()
    private var selectedGuid: String? = MmkvManager.getSelectServer()
    private var query = ""

    fun submitProfiles(profiles: List<ServersCache>) {
        allProfiles = profiles
        selectedGuid = MmkvManager.getSelectServer()
        filter(query)
    }

    fun notifyServerUpdated(guid: String) {
        val index = visibleProfiles.indexOfFirst { it.guid == guid }
        if (index >= 0) {
            notifyItemChanged(index)
        }
    }

    fun filter(value: String) {
        query = value.trim().lowercase(Locale.ROOT)
        visibleProfiles = if (query.isEmpty()) {
            allProfiles
        } else {
            allProfiles.filter { item ->
                item.profile.remarks.lowercase(Locale.ROOT).contains(query) ||
                    item.profile.server.orEmpty().lowercase(Locale.ROOT).contains(query) ||
                    item.profile.configType.name.lowercase(Locale.ROOT).contains(query)
            }
        }
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ServerViewHolder {
        val binding = ItemServerPickerBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return ServerViewHolder(binding)
    }

    override fun getItemCount() = visibleProfiles.size

    override fun onBindViewHolder(holder: ServerViewHolder, position: Int) {
        val item = visibleProfiles[position]
        val profile = item.profile
        val context = holder.binding.root.context
        val address = profile.getServerAddressAndPort()

        holder.binding.tvServerName.text = profile.remarks.ifBlank { address }
        holder.binding.tvServerDetails.text = context.getString(
            R.string.home_server_summary,
            address,
            profile.configType.name
        )
        holder.binding.tvServerSelected.visibility =
            if (item.guid == selectedGuid) View.VISIBLE else View.GONE

        val affiliation = MmkvManager.decodeServerAffiliationInfo(item.guid)
        val delay = affiliation?.testDelayMillis ?: 0L
        holder.binding.tvServerPing.text = affiliation?.getTestDelayString().orEmpty()
        val pingColor = when {
            delay < 0L -> R.color.colorPingRed
            delay == 0L -> R.color.colorTextSecondary
            delay < 150L -> R.color.colorPing
            delay < 400L -> R.color.colorPingMedium
            else -> R.color.colorPingRed
        }
        holder.binding.tvServerPing.setTextColor(ContextCompat.getColor(context, pingColor))

        holder.binding.serverItemRoot.setOnClickListener {
            onSelect(item.guid)
        }
        val canEditAddress = profile.hasEditableServerAddress()
        holder.binding.serverItemRoot.setOnLongClickListener(
            if (canEditAddress) View.OnLongClickListener {
                onEditAddress(item.guid)
                true
            } else null
        )
        holder.binding.serverItemRoot.isLongClickable = canEditAddress
        holder.binding.btnServerActions.setOnClickListener { view ->
            showActions(view, item.guid, canEditAddress)
        }
    }

    private fun showActions(anchor: View, guid: String, canEditAddress: Boolean) {
        val context = anchor.context
        PopupMenu(context, anchor).apply {
            if (canEditAddress) {
                menu.add(Menu.NONE, ACTION_EDIT_ADDRESS, 0, context.getString(R.string.server_picker_edit_address))
            }
            menu.add(Menu.NONE, ACTION_EDIT_IDENTITY, 1, context.getString(R.string.server_picker_edit_identity))
            menu.add(Menu.NONE, ACTION_RENAME, 2, context.getString(R.string.server_picker_rename))
            menu.add(Menu.NONE, ACTION_DELETE, 3, context.getString(R.string.server_picker_delete))
            setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    ACTION_EDIT_ADDRESS -> onEditAddress(guid)
                    ACTION_EDIT_IDENTITY -> onEditIdentity(guid)
                    ACTION_RENAME -> onRename(guid)
                    ACTION_DELETE -> onDelete(guid)
                    else -> return@setOnMenuItemClickListener false
                }
                true
            }
            show()
        }
    }

    class ServerViewHolder(val binding: ItemServerPickerBinding) :
        RecyclerView.ViewHolder(binding.root)

    private companion object {
        const val ACTION_EDIT_IDENTITY = 1
        const val ACTION_RENAME = 2
        const val ACTION_DELETE = 3
        const val ACTION_EDIT_ADDRESS = 4
    }
}
