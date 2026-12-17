package com.deangelis.bes.plugin.secondscreen

import com.deangelis.bes.plugin.api.BaseBesPluginActivity
import com.deangelis.bes.plugin.api.BaseBesPluginService
import com.deangelis.bes.plugin.api.BesPluginContract

class SecondScreenPluginService : BaseBesPluginService() {
    override val plugin = BesPluginContract.Plugin.SecondScreen
    override fun hasRequiredPermissions(): Boolean = true
}

class SecondScreenPluginActivity : BaseBesPluginActivity() {
    override val plugin = BesPluginContract.Plugin.SecondScreen
}
