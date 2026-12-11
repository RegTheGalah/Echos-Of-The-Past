package com.reg_the_galah.ghostrecorder;

import com.reg_the_galah.ghostrecorder.client.ClientHandler;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.event.entity.EntityAttributeCreationEvent;

@Mod(GhostRecorderMod.MODID)
public class GhostRecorderMod {
    public static final String MODID = "ghostrecorder";
    public GhostRecorderMod(IEventBus modBus, net.neoforged.fml.ModContainer modContainer) {
        modContainer.registerConfig(net.neoforged.fml.config.ModConfig.Type.COMMON, GhostConfig.SPEC);
        // GUI config menu: Mods -> Config opens our slider screen (also K key in-game)
        // Explicit cast fixes ambiguous overload: (Class<T>, T) vs (Class<T>, Supplier<T>)
        // We want the T overload - pass the factory instance directly, not a Supplier.
        modContainer.registerExtensionPoint(net.neoforged.neoforge.client.gui.IConfigScreenFactory.class,
                (net.neoforged.neoforge.client.gui.IConfigScreenFactory) (minecraft, screen) -> new com.reg_the_galah.ghostrecorder.client.GhostConfigScreen(screen));
        ModEntities.ENTITIES.register(modBus);
        modBus.addListener(ClientHandler::registerKeys);
        modBus.addListener(ClientHandler::registerRenderers);
        modBus.addListener(this::registerAttributes);
    }

    private void registerAttributes(EntityAttributeCreationEvent event) {
        event.put(ModEntities.GHOST.get(), LivingEntity.createLivingAttributes()
                .add(Attributes.MAX_HEALTH, 20.0D)
                .add(Attributes.MOVEMENT_SPEED, 1.0D)
                .build());
    }
}
