package com.haikalat.host.renderer.graph;

import com.kaleblangley.haikalat.graph.compiler.PassDependencyCompiler;
import com.kaleblangley.haikalat.graph.compiler.PassDependencyCompiler.PassSpec;

import java.util.ArrayList;
import java.util.List;

/** Compile a linear sequence once when the owning layout is initialized. */
public final class PassOrder {
    private PassOrder() {}

    @SafeVarargs
    public static <P extends Enum<P>> P[] compile(P... passes) {
        var specs = new ArrayList<PassSpec>(passes.length);
        List<String> previous = List.of();
        for (var pass : passes) {
            specs.add(new PassSpec(pass.name(), previous));
            previous = List.of(pass.name());
        }

        var order = PassDependencyCompiler.compile(specs);
        P[] result = passes.clone();
        for (int i = 0; i < result.length; i++) {
            result[i] = Enum.valueOf(passes[i].getDeclaringClass(), order.get(i));
        }
        return result;
    }
}
