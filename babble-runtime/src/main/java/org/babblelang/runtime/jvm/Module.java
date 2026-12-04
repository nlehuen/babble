package org.babblelang.runtime.jvm;

import java.util.Set;
import org.babblelang.common.LogicalPaths;

/**
 * What {@code import("file.ba")} returns: the exported names of a file, as read-only members. A
 * member reads the current value of the definition, so a module imported in a cycle, before its
 * definitions ran, fails with "Name used before definition" like any other early use.
 */
public final class Module implements HasMembers {
    /**
     * {@code import} takes a name with this extension for a Babble file, a {@code std/...} path for
     * a standard library module ({@code BIP051-D3}), or any other name for a Java package.
     */
    public static final String EXTENSION = LogicalPaths.EXTENSION;

    /**
     * Logical prefix for standard library modules ({@code import("std/math")}, {@code BIP051-D3}).
     */
    public static final String STD_PREFIX = LogicalPaths.STD_PREFIX;

    /**
     * True when {@code name} names a standard library module ({@code std/<path>} without {@code
     * .ba}).
     */
    public static boolean isStdPath(String name) {
        return LogicalPaths.isStdPath(name);
    }

    /** True when {@code name} mistakenly adds a {@code .ba} suffix to a {@code std/...} import. */
    public static boolean isStdWithBaExtension(String name) {
        return LogicalPaths.isStdWithBaExtension(name);
    }

    /**
     * True when {@code import(name)} targets a Babble module (either {@code *.ba} or {@code
     * std/...}).
     */
    public static boolean isBabbleModulePath(String name) {
        return LogicalPaths.isBabbleModulePath(name);
    }

    private final String name;
    private final Namespace root;
    private final String[] exportNames;
    private final Slot<Object>[] exportSlots;
    private final Set<String> exports;

    @SuppressWarnings("unchecked")
    public Module(String name, Namespace root, String[] exports) {
        this.name = name;
        this.root = root;
        this.exportNames = exports.clone();
        this.exportSlots = (Slot<Object>[]) new Slot<?>[exports.length];
        this.exports = Set.of(exports);
    }

    /** The path of the file, as it shows in error messages. */
    public String name() {
        return name;
    }

    public Set<String> exports() {
        return exports;
    }

    public int exportIndex(String member) {
        for (int i = 0; i < exportNames.length; i++) {
            if (exportNames[i].equals(member)) {
                return i;
            }
        }
        return -1;
    }

    public Object exportAt(int index) {
        if (index < 0 || index >= exportNames.length) {
            throw new BabbleException("No such export index: " + index + " in " + name);
        }
        Slot<Object> slot = exportSlots[index];
        if (slot == null) {
            slot = root.get(exportNames[index]);
            exportSlots[index] = slot;
        }
        return slot.get();
    }

    public boolean isExportFinal(int index) {
        if (index < 0 || index >= exportNames.length) {
            return false;
        }
        Slot<Object> slot = exportSlots[index];
        if (slot == null) {
            slot = root.get(exportNames[index]);
            exportSlots[index] = slot;
        }
        return slot != null && slot.isFinal();
    }

    @Override
    public Object getMember(String member, boolean own) {
        if (!exports.contains(member)) {
            throw new BabbleException("No such export: " + member + " in " + name);
        }
        return root.lookup(member);
    }

    @Override
    public void setMember(String member, Object value, boolean own) {
        throw new BabbleException(
                exports.contains(member)
                        ? "Cannot assign to an export: " + member
                        : "No such export: " + member + " in " + name);
    }

    @Override
    public String toString() {
        return "module " + name;
    }
}
