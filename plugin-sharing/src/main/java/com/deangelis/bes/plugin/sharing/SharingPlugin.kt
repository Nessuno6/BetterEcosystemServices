package com.deangelis.bes.plugin.sharing

import com.deangelis.bes.plugin.api.BaseBesPluginActivity
import com.deangelis.bes.plugin.api.BaseBesPluginService
import com.deangelis.bes.plugin.api.BesPluginContract

class SharingPluginService : BaseBesPluginService() {
    override val plugin = BesPluginContract.Plugin.Sharing
    override fun hasRequiredPermissions(): Boolean = true
}

class SharingPluginActivity : BaseBesPluginActivity() {
    override val plugin = BesPluginContract.Plugin.Sharing
}
