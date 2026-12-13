package com.imps.refill;

import meteordevelopment.meteorclient.addons.MeteorAddon;
import meteordevelopment.meteorclient.systems.modules.Modules;

public class RefillAddon extends MeteorAddon {
    @Override
    public void onInitialize() {
        Modules.get().add(new ObsiRefill());
        Modules.get().add(new ObsiDefensa());
        Modules.get().add(new ObsiAvance());
    }

    @Override
    public String getPackage() {
        return "com.imps.refill";
    }
}
