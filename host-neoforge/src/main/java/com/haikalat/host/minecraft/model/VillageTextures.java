package com.haikalat.host.minecraft.model;

import com.haikalat.host.renderer.api.input.EntityBatch.Hat;
import com.haikalat.host.renderer.api.input.EntityBatch.Outfit;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.metadata.animation.VillagerMetaDataSection;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.npc.VillagerData;
import net.minecraft.world.entity.npc.VillagerType;
import net.minecraft.world.entity.npc.VillagerProfession;
import java.io.IOException;
import java.util.IdentityHashMap;

/** Resource locations and hat metadata belong to the current resource generation.
 * Resolve the actual GL name at use time, including after a texture replacement. */
public final class VillageTextures {
    private record Sheet(ResourceLocation location,Hat hat) {}
    private static final String BASE="textures/entity/villager/";
    private static final ResourceLocation[] BADGES=java.util.stream.Stream.of("stone","iron","gold","emerald","diamond")
            .map(s -> ResourceLocation.withDefaultNamespace(BASE+"profession_level/"+s+".png"))
            .toArray(ResourceLocation[]::new);
    private final Minecraft game;
    private final TextureKeys textures;
    private final IdentityHashMap<VillagerType,Sheet> origins=new IdentityHashMap<>();
    private final IdentityHashMap<VillagerProfession,Sheet> jobs=new IdentityHashMap<>();
    private final Outfit output=new Outfit();

    public VillageTextures(Minecraft game, TextureKeys textures) {
        this.game = game;
        this.textures = textures;
    }

    public Outfit read(VillagerData data,boolean young) {
        var type=data.getType();
        var profession=data.getProfession();
        var local=origins.get(type);
        if (local==null) {
            local=load("type",BuiltInRegistries.VILLAGER_TYPE.getKey(type));
            origins.put(type,local);
        }
        output.local=texture(local.location);
        output.localHat=local.hat;
        output.jobHat=Hat.NONE;
        output.job=output.badge=0;
        if (profession!=VillagerProfession.NONE) {
            var role=jobs.get(profession);
            if (role==null) {
                role=load("profession",BuiltInRegistries.VILLAGER_PROFESSION.getKey(profession));
                jobs.put(profession,role);
            }
            output.jobHat=role.hat;
            if (!young) {
                output.job=texture(role.location);
                if (profession!=VillagerProfession.NITWIT)
                    output.badge=texture(BADGES[Math.clamp(data.getLevel(),1,BADGES.length)-1]);
            }
        }
        return output;
    }

    private int texture(ResourceLocation id) { return textures.key(id); }

    private Sheet load(String folder,ResourceLocation key) {
        var location=key.withPath(path -> BASE+folder+"/"+path+".png");
        var resource=game.getResourceManager().getResource(location);
        if (resource.isPresent()) {
            try {
                var metadata=resource.get().metadata().getSection(VillagerMetaDataSection.SERIALIZER);
                if (metadata.isPresent()) return new Sheet(location,switch(metadata.get().getHat()) {
                    case FULL -> Hat.FULL;
                    case PARTIAL -> Hat.PARTIAL;
                    default -> Hat.NONE;
                });
            } catch (IOException ignored) {
                // A missing or unreadable optional hint has no effect on the base head.
            }
        }
        return new Sheet(location,Hat.NONE);
    }
}
