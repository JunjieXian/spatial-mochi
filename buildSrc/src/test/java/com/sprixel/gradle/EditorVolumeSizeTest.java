package com.sprixel.gradle;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class EditorVolumeSizeTest {
    private static final String DEFAULT_SCENE = "Sources/Scenes/Default.usda";
    private static final String SNAPSHOT = "unitType=Meter\nx=750\ny=500\nz=500\n";

    @Test
    public void formatsEditorDpAsMetersWithoutTrailingZeroes() {
        assertMeterSize("750", "500", "500", "0.6x0.4x0.4");
        assertMeterSize("500", "375", "375", "0.4x0.3x0.3");
        assertMeterSize("1250", "1250", "1250", "1x1x1");
        assertMeterSize("1", "2", "3", "0.0008x0.0016x0.0024");
    }

    @Test
    public void formatsBothDevicePointUnitsAsIntegerDp() {
        for (String unit : new String[] {"DevicePoint", "Dp"}) {
            var volume = resolveEditor(entry("Volume", DEFAULT_SCENE, unit, "960", "720", "640"));
            assertEquals("960x720x640", volume.manifestSize());
            assertEquals("dp", volume.manifestUnit());
        }
    }

    @Test
    public void prefersExactDefaultVolumeOverOtherScenesAndIgnoresStage() {
        var volume = resolveEditor(
                entry("Stage", DEFAULT_SCENE, "Meter", "10", "10", "10"),
                entry("Volume", "Sources/Scenes/Other.usda", "Meter", "20", "20", "20"),
                entry("Volume", "Migrated/Default.usda", "Meter", "30", "30", "30"),
                entry("Volume", DEFAULT_SCENE, "Meter", "750", "500", "500"));
        assertEquals("0.6x0.4x0.4", volume.manifestSize());
    }

    @Test
    public void usesDefaultSceneBasenameBeforeFirstVolume() {
        var volume = resolveEditor(
                entry("Volume", "Sources/Scenes/AnotherDefault.usda", "Meter", "20", "20", "20"),
                entry("Volume", "Migrated/Default.usda", "Meter", "750", "500", "500"));
        assertEquals("0.6x0.4x0.4", volume.manifestSize());
    }

    @Test
    public void usesFirstVolumeIfDefaultIsNotPresent() {
        var volume = resolveEditor(
                entry("Stage", DEFAULT_SCENE, "Meter", "10", "10", "10"),
                entry("Volume", "Sources/Scenes/First.usda", "Meter", "750", "500", "500"),
                entry("Volume", "Sources/Scenes/Second.usda", "Meter", "1000", "1000", "1000"));
        assertEquals("0.6x0.4x0.4", volume.manifestSize());
    }

    @Test
    public void usesSnapshotWhenEditorSettingsAreMissing() {
        var result = EditorVolumeSize.resolve(null, () -> SNAPSHOT);
        assertEquals("0.6x0.4x0.4", result.volume().manifestSize());
        assertEquals("meters", result.volume().manifestUnit());
        assertTrue(result.fallbackReason().contains("missing"));
    }

    @Test
    public void usesDevicePointSnapshotWithoutConvertingToMeters() {
        var result = EditorVolumeSize.resolve(null, () -> "unitType=DevicePoint\nx=750\ny=500\nz=500\n");
        assertEquals("750x500x500", result.volume().manifestSize());
        assertEquals("dp", result.volume().manifestUnit());
    }

    @Test
    public void usesSnapshotWhenEditorSettingsAreInvalid() {
        for (String invalid : new String[] {
                "not JSON", "{}", settings(entry("Stage", DEFAULT_SCENE, "Meter", "1", "1", "1")),
                settings(entry("Volume", DEFAULT_SCENE, "Meter", "0", "1", "1")),
                settings(entry("Volume", DEFAULT_SCENE, "Meter", "1", "-1", "1")),
                settings(entry("Volume", DEFAULT_SCENE, "Dp", "1", "1", "1.5")),
                settings(entry("Volume", DEFAULT_SCENE, "Meter", "1", "1", "null")),
                settings(entry("Volume", DEFAULT_SCENE, "Pixels", "1", "1", "1"))}) {
            var result = EditorVolumeSize.resolve(invalid, () -> SNAPSHOT);
            assertEquals("0.6x0.4x0.4", result.volume().manifestSize());
            assertTrue(result.fallbackReason().contains("invalid"));
        }
    }

    @Test
    public void failsClearlyIfNeitherSourceIsUsable() {
        var missing = assertThrows(IllegalArgumentException.class, () -> EditorVolumeSize.resolve(null, () -> null));
        assertTrue(missing.getMessage().contains("No editor-container-size.properties snapshot"));
        var invalid = assertThrows(IllegalArgumentException.class, () -> EditorVolumeSize.resolve(null, () -> "x=0"));
        assertTrue(invalid.getMessage().contains("snapshot is invalid"));
    }

    private static void assertMeterSize(String x, String y, String z, String expected) {
        var volume = resolveEditor(entry("Volume", DEFAULT_SCENE, "Meter", x, y, z));
        assertEquals(expected, volume.manifestSize());
        assertEquals("meters", volume.manifestUnit());
        assertEquals(z, volume.snapshotProperties().get("z"));
    }

    private static EditorVolumeSize resolveEditor(String... entries) {
        var result = EditorVolumeSize.resolve(settings(entries), () -> {
            throw new AssertionError("A valid Editor configuration must not read the snapshot");
        });
        assertNull(result.fallbackReason());
        return result.volume();
    }

    private static String settings(String... entries) {
        return "{\"vectors\":{\"__elements\":[" + String.join(",", entries) + "]}}";
    }

    private static String entry(String type, String path, String unit, String x, String y, String z) {
        return """
                {"containerType":"%s","scenePath":"%s","unitType":"%s","volumeSize":{"x":%s,"y":%s,"z":%s}}
                """.formatted(type, path, unit, x, y, z);
    }
}
