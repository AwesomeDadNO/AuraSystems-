package no.aura.amp.desktop.core

import no.aura.connect.pairing.AuraApp
import no.aura.connect.pairing.SharedCoreProfile
import no.aura.connect.pairing.SiblingRegistration

interface SharedCoreProfileProvider {
    fun read(app: AuraApp): SharedCoreProfile?
    fun publish(app: AuraApp, profile: SharedCoreProfile): Boolean
    fun clear(app: AuraApp)
}

interface CoreSiblingBrokerProvider {
    fun start(
        register: suspend (AuraApp, String) -> SiblingRegistration?,
        route: (String, Int) -> String?,
    ): Boolean
    suspend fun registerFromPeer(id: String): SiblingRegistration?
}
