package org.babblelang.analysis.types;

import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.InstanceType;
import org.babblelang.analysis.model.IntersectionType;
import org.babblelang.analysis.model.JavaInstanceType;
import org.babblelang.analysis.model.OpenCollectionSpec;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;

/**
 * Capability-dependent subtyping and mutation checks for open collection implementations ({@code
 * BIP106-D4}).
 *
 * <p>A Babble class or record implementing an open collection interface ({@code list}, {@code set},
 * {@code sortedset}, {@code map}, {@code sortedmap}, {@code entry}) without its changing members is
 * a read-only implementation: it converts freely to {@code const} collection views ({@code const
 * borrowed}, {@code const shared}), while converting it to a {@code mut} collection or calling an
 * omitted changing method on it is a compile-time error naming the missing members.
 */
public final class OpenCollectionCapRules {
    private OpenCollectionCapRules() {}

    /** Failure detail when a read-only open collection converts to a {@code mut} target. */
    public record MissingMutConversion(
            String implName, OpenCollectionSpec targetSpec, List<String> missingMembers) {
        public String formatConversionError() {
            return "Cannot use read-only "
                    + targetSpec.keyword
                    + " "
                    + implName
                    + " as mut "
                    + targetSpec.keyword
                    + ": implement "
                    + String.join(", ", missingMembers);
        }

        public String formatMethodCallError(String methodName) {
            return "Cannot call mut method "
                    + methodName
                    + " on read-only "
                    + targetSpec.keyword
                    + " "
                    + implName
                    + ": implement "
                    + String.join(", ", missingMembers);
        }
    }

    /**
     * Checks whether converting {@code srcType} into {@code dstType} with target capability {@code
     * dstCap} violates {@code BIP106-D4} because {@code dstCap} is {@code mut} and {@code srcType}
     * omits changing members required by an open collection in {@code dstType}.
     */
    public static MissingMutConversion checkMutTransfer(
            Type srcType, Capability dstCap, Type dstType) {
        if (dstCap == null
                || !dstCap.isMut()
                || srcType == null
                || dstType == null
                || srcType == Type.ERROR
                || dstType == Type.ERROR
                || srcType == Type.NOTHING) {
            return null;
        }
        Set<OpenCollectionSpec> targetSpecs = targetOpenSpecs(dstType);
        if (targetSpecs.isEmpty()) {
            return null;
        }
        for (Type srcArm : Type.membersOf(srcType)) {
            if (srcArm == Type.NULL || srcArm == Type.NOTHING) {
                continue;
            }
            if (srcArm instanceof InstanceType inst) {
                TypeDescriptor desc = inst.descriptor();
                for (OpenCollectionSpec targetSpec : targetSpecs) {
                    List<String> missing = desc.missingOpenWriteMembers(targetSpec);
                    if (missing != null && !missing.isEmpty()) {
                        return new MissingMutConversion(desc.name, targetSpec, missing);
                    }
                }
            }
        }
        return null;
    }

    /**
     * Checks whether calling {@code methodName} (or writing {@code .at(i) = v} when {@code
     * methodName} is {@code "set"}) directly on {@code receiverType} violates {@code BIP106-D4}.
     */
    public static MissingMutConversion checkDirectChangingCall(
            Type receiverType, String methodName) {
        if (receiverType == null || methodName == null) {
            return null;
        }
        for (Type arm : Type.membersOf(receiverType)) {
            if (!(arm instanceof InstanceType inst)) {
                continue;
            }
            TypeDescriptor desc = inst.descriptor();
            if (desc.openCollectionSpec != null) {
                continue;
            }
            for (OpenCollectionSpec spec : desc.allOpenCollectionSpecs()) {
                if (!spec.changingMembers.contains(methodName)) {
                    continue;
                }
                List<String> missing = desc.missingOpenWriteMembers(spec);
                if (missing != null && !missing.isEmpty()) {
                    // Allow if the class explicitly declared its own method of that exact name.
                    TypeDescriptor.Member own = desc.members.get(methodName);
                    if (own != null && own.hasFunction) {
                        continue;
                    }
                    return new MissingMutConversion(desc.name, spec, missing);
                }
            }
        }
        return null;
    }

    /**
     * Whether {@code branchType} is a read-only open collection implementation when viewed at
     * {@code joinedType} (e.g. {@code if c then Squares(4) else list(1, 2)}), requiring the joined
     * expression's capability to demote to {@code const}.
     */
    public static boolean requiresConstBranchJoin(Type branchType, Type joinedType) {
        return checkMutTransfer(branchType, Capability.MUT_BORROWED, joinedType) != null;
    }

    /**
     * Whether {@code target} is or extends an open collection interface (used by {@link
     * RuntimeTypeOps} so narrowing {@code mut any} to a non-generic Babble sub-interface of {@code
     * list} cannot launder a read-only implementation into {@code mut}).
     */
    public static boolean hasOpenCollectionSupertype(Type target) {
        Type base = Type.withoutNull(target);
        if (base instanceof InstanceType inst) {
            return !inst.descriptor().allOpenCollectionSpecs().isEmpty();
        }
        if (base instanceof IntersectionType inter) {
            for (Type m : inter.members()) {
                if (hasOpenCollectionSupertype(m)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static Set<OpenCollectionSpec> targetOpenSpecs(Type dstType) {
        Set<OpenCollectionSpec> out = new LinkedHashSet<>();
        collectTargetOpenSpecs(dstType, out, Collections.newSetFromMap(new IdentityHashMap<>()));
        return out;
    }

    private static void collectTargetOpenSpecs(
            Type type, Set<OpenCollectionSpec> out, Set<TypeDescriptor> seen) {
        for (Type arm : Type.membersOf(type)) {
            if (arm == Type.NULL) {
                continue;
            }
            if (arm instanceof IntersectionType inter) {
                for (Type m : inter.members()) {
                    collectTargetOpenSpecs(m, out, seen);
                }
                continue;
            }
            if (arm instanceof JavaInstanceType ji) {
                Class<?> raw = ji.type();
                OpenCollectionSpec spec = OpenCollectionSpec.forTargetJavaType(raw);
                if (spec != null) {
                    out.add(spec);
                } else if (raw == Collection.class) {
                    // Widening a read-only list/set to `mut java.util.Collection` must also be
                    // blocked!
                    out.add(OpenCollectionSpec.LIST);
                    out.add(OpenCollectionSpec.SET);
                }
            } else if (arm instanceof InstanceType inst) {
                TypeDescriptor desc = inst.descriptor();
                // Only widenings to interfaces (open collection interfaces or user sub-interfaces
                // that still leave changing members unimplemented) restrict mutability; keeping a
                // concrete class at its own nominal type `mut MyClass` allows mutating its own var
                // fields while `checkDirectChangingCall` blocks omitted collection mutators.
                if (desc.isInterface() && seen.add(desc)) {
                    if (desc.openCollectionSpec != null) {
                        out.add(desc.openCollectionSpec);
                    } else {
                        for (OpenCollectionSpec spec : desc.allOpenCollectionSpecs()) {
                            List<String> missing = desc.missingOpenWriteMembers(spec);
                            if (missing != null && !missing.isEmpty()) {
                                out.add(spec);
                            }
                        }
                    }
                }
            }
        }
    }
}
