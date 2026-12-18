package com.haikalat.host.transform.scan;

import com.haikalat.host.transform.match.Signature;
import cpw.mods.modlauncher.Launcher;
import cpw.mods.modlauncher.api.IModuleLayerManager;

/** Check the actual GAME module graph without initializing the target or the bridge. */
public final class BridgeVisibility {
    public static boolean visible(String name) {
        var layer = Launcher.INSTANCE.findLayerManager()
                .flatMap(layers -> layers.getLayer(IModuleLayerManager.Layer.GAME)).orElse(null);
        if (layer == null) return false;
        String pkg = name.substring(0, name.lastIndexOf('/')).replace('/', '.');
        String bridge = Signature.BRIDGE.substring(0, Signature.BRIDGE.lastIndexOf('/')).replace('/', '.');
        Module caller = null, host = null;
        for (var module : layer.modules()) {
            if (module.getPackages().contains(pkg)) {
                if (caller != null) return false;
                caller = module;
            }
            if (module.getPackages().contains(bridge)) {
                if (host != null) return false;
                host = module;
            }
        }
        return caller != null && host != null && caller.canRead(host) && host.isExported(bridge, caller)
                && caller.getClassLoader() == host.getClassLoader()
                && caller.getClassLoader().getResource(Signature.BRIDGE + ".class") != null;
    }

    private BridgeVisibility() {}
}
