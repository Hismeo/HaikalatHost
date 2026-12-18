package com.haikalat.host.transform;

import com.haikalat.host.transform.report.Report;
import com.haikalat.host.transform.rewrite.CallbackSites;
import com.haikalat.host.transform.rewrite.DebugGuard;
import com.haikalat.host.transform.scan.BridgeVisibility;
import com.haikalat.host.transform.scan.ModScan;
import cpw.mods.modlauncher.api.ITransformer;
import cpw.mods.modlauncher.api.ITransformerVotingContext;
import cpw.mods.modlauncher.api.TargetType;
import cpw.mods.modlauncher.api.TransformerVoteResult;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import net.neoforged.neoforgespi.coremod.ICoreMod;
import org.objectweb.asm.tree.ClassNode;

public final class SiteCore implements ICoreMod {
    @Override public Iterable<? extends ITransformer<?>> getTransformers() {
        if (!Boolean.getBoolean("haikalathost.asm") || !Boolean.getBoolean("haikalathost.optimized")) return List.of();
        String requested = System.getProperty("haikalathost.asm.classes", "");
        var found = new java.util.HashSet<>(new ModScan().scan(Path.of("mods"), requested));
        // The two built-in monitors live in the platform library, outside the mods directory.
        for (String entry : requested.split(",")) {
            String name = entry.trim().replace('/', '.');
            if (DebugGuard.supported(name)) found.add(name);
        }
        Report.note("Discovered " + found.size() + " candidate classes");
        return found.isEmpty() ? List.of() : List.of(new Transform(Set.copyOf(found)));
    }

    private record Transform(Set<String> candidates) implements ITransformer<ClassNode> {
        @Override public Set<Target<ClassNode>> targets() {
            return candidates.stream().map(Target::targetClass).collect(Collectors.toUnmodifiableSet());
        }

        @Override public TargetType<ClassNode> getTargetType() { return TargetType.CLASS; }

        @Override public TransformerVoteResult castVote(ITransformerVotingContext context) {
            return TransformerVoteResult.YES;
        }

        @Override public ClassNode transform(ClassNode type, ITransformerVotingContext context) {
            if (!candidates.contains(type.name.replace('/', '.'))) return type;
            try {
                if (!BridgeVisibility.visible(type.name)) {
                    Report.note("No visible runtime bridge for " + type.name);
                } else if (!(DebugGuard.supported(type.name.replace('/', '.'))
                        ? DebugGuard.rewrite(type) : new CallbackSites(type).rewrite())) {
                    Report.note("No proof for " + type.name + ", preserving original bytecode");
                }
            } catch (RuntimeException | LinkageError failure) {
                Report.note("Could not verify " + type.name + ": " + failure);
            }
            return type;
        }
    }
}
