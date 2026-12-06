package com.sprixel.gradle;

import groovy.json.JsonException;
import groovy.json.JsonSlurper;

import java.io.IOException;
import java.io.StringReader;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.function.Supplier;

public record EditorVolumeSize(BigInteger x, BigInteger y, BigInteger z, Unit unit) {
    private static final String ENTRY_SCENE = "Sources/Scenes/Default.usda";

    public record Resolution(EditorVolumeSize volume, String fallbackReason) {}

    public static Resolution resolve(String editorJson, Supplier<String> snapshotText) {
        if (editorJson == null) {
            return useSnapshot(snapshotText, "EditorContainerSettings.json is missing.");
        }
        try {
            return new Resolution(parseEditor(editorJson), null);
        } catch (IllegalArgumentException | JsonException exception) {
            return useSnapshot(snapshotText, "EditorContainerSettings.json is invalid: " + exception.getMessage());
        }
    }

    private static Resolution useSnapshot(Supplier<String> snapshotText, String reason) {
        String text = snapshotText.get();
        if (text == null) {
            throw new IllegalArgumentException(reason + " No editor-container-size.properties snapshot is available.");
        }
        var properties = new Properties();
        try {
            properties.load(new StringReader(text));
            return new Resolution(fromValues(properties, properties.getProperty("unitType")), reason);
        } catch (IOException | IllegalArgumentException exception) {
            throw new IllegalArgumentException(reason + " The editor-container-size.properties snapshot is invalid.", exception);
        }
    }

    private static EditorVolumeSize parseEditor(String json) {
        if (!(new JsonSlurper().parseText(json) instanceof Map<?, ?> settings)
                || !(settings.get("vectors") instanceof Map<?, ?> vectors)
                || !(vectors.get("__elements") instanceof List<?> entries)) {
            throw new IllegalArgumentException("Expected vectors.__elements.");
        }
        Map<?, ?> volume = selectVolume(entries);
        if (!(volume.get("volumeSize") instanceof Map<?, ?> size)) {
            throw new IllegalArgumentException("Selected Volume has no volumeSize.");
        }
        return fromValues(size, volume.get("unitType"));
    }

    private static Map<?, ?> selectVolume(List<?> entries) {
        Map<?, ?> firstVolume = null;
        Map<?, ?> defaultVolume = null;
        for (Object entry : entries) {
            if (!(entry instanceof Map<?, ?> volume) || !"Volume".equals(volume.get("containerType"))) {
                continue;
            }
            if (firstVolume == null) {
                firstVolume = volume;
            }
            if (volume.get("scenePath") instanceof String path) {
                String normalizedPath = path.replace('\\', '/');
                if (normalizedPath.equals(ENTRY_SCENE)) {
                    return volume;
                }
                if (defaultVolume == null && (normalizedPath.equals("Default.usda")
                        || normalizedPath.endsWith("/Default.usda"))) {
                    defaultVolume = volume;
                }
            }
        }
        if (defaultVolume != null) {
            return defaultVolume;
        }
        if (firstVolume != null) {
            return firstVolume;
        }
        throw new IllegalArgumentException("No Volume entry in vectors.__elements.");
    }

    private static EditorVolumeSize fromValues(Map<?, ?> values, Object unitType) {
        return new EditorVolumeSize(
                positiveInteger(values.get("x"), "x"),
                positiveInteger(values.get("y"), "y"),
                positiveInteger(values.get("z"), "z"),
                Unit.fromEditor(unitType));
    }

    private static BigInteger positiveInteger(Object value, String axis) {
        try {
            if (value instanceof Number || value instanceof String) {
                BigInteger integer = new BigDecimal(value.toString()).toBigIntegerExact();
                if (integer.signum() > 0) {
                    return integer;
                }
            }
        } catch (NumberFormatException | ArithmeticException exception) {
            throw new IllegalArgumentException("volumeSize." + axis + " must be a positive integer.", exception);
        }
        throw new IllegalArgumentException("volumeSize." + axis + " must be a positive integer.");
    }

    public String manifestSize() {
        return unit.format(x) + "x" + unit.format(y) + "x" + unit.format(z);
    }

    public String manifestUnit() {
        return unit.manifestUnit;
    }

    public Map<String, String> snapshotProperties() {
        return Map.of("unitType", unit.editorUnit, "x", x.toString(), "y", y.toString(), "z", z.toString());
    }

    public enum Unit {
        METERS("Meter", "meters"),
        DEVICE_POINTS("DevicePoint", "dp");

        // The Editor stores volumeSize in dp for all unit types, at 1250 dp per meter.
        private static final BigDecimal METERS_PER_DP = new BigDecimal("0.0008");

        private final String editorUnit;
        private final String manifestUnit;

        Unit(String editorUnit, String manifestUnit) {
            this.editorUnit = editorUnit;
            this.manifestUnit = manifestUnit;
        }

        private static Unit fromEditor(Object unitType) {
            if (METERS.editorUnit.equals(unitType)) {
                return METERS;
            }
            if (DEVICE_POINTS.editorUnit.equals(unitType) || "Dp".equals(unitType)) {
                return DEVICE_POINTS;
            }
            throw new IllegalArgumentException("Unsupported Volume unitType: " + unitType);
        }

        private String format(BigInteger dimension) {
            return this == METERS
                    ? new BigDecimal(dimension).multiply(METERS_PER_DP).stripTrailingZeros().toPlainString()
                    : dimension.toString();
        }
    }
}
