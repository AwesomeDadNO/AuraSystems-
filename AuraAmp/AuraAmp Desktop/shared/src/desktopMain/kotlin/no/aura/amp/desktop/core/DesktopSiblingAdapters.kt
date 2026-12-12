package no.aura.amp.desktop.core

import no.aura.connect.pairing.AuraApp
import no.aura.connect.pairing.DesktopCoreBroker
import no.aura.connect.pairing.SharedCoreProfile
import no.aura.connect.pairing.SharedCoreProfileStore
import no.aura.connect.pairing.SiblingRegistration

class DesktopSharedCoreProfileAdapter(
    private val delegate: SharedCoreProfileStore = SharedCoreProfileStore(),
) : SharedCoreProfileProvider {
    override fun read(app: AuraApp): SharedCoreProfile? = delegate.read(app)
    override fun publish(app: AuraApp, profile: SharedCoreProfile): Boolean = delegate.publish(app, profile)
    override fun clear(app: AuraApp) = delegate.clear(app)
}

class DesktopCoreBrokerAdapter(
    private val delegate: DesktopCoreBroker,
) : CoreSiblingBrokerProvider {
    override fun start(
        register: suspend (AuraApp, String) -> SiblingRegistration?,
        route: (String, Int) -> String?,
    ): Boolean = delegate.start(register, route)

    override suspend fun registerFromPeer(id: String): SiblingRegistration? =
        delegate.registerFromPeer(id)
}
