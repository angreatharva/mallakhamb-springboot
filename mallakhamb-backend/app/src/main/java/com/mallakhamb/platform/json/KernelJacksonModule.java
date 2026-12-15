package com.mallakhamb.platform.json;

import com.mallakhamb.kernel.id.EntityId;
import com.mallakhamb.kernel.number.JsNumber;
import com.mallakhamb.kernel.time.JsDate;
import com.mallakhamb.kernel.vocabulary.AgeGroup;
import com.mallakhamb.kernel.vocabulary.CompetitionType;
import com.mallakhamb.kernel.vocabulary.VocabularyTypes;
import com.mallakhamb.kernel.wire.DisplayForm;
import com.mallakhamb.kernel.wire.WireEnum;
import com.mallakhamb.platform.error.ErrorCode;
import com.mallakhamb.platform.error.ErrorDetailValue;
import com.mallakhamb.realtime.api.RealtimeEvent;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import tools.jackson.core.JsonGenerator;
import tools.jackson.core.JsonParser;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.SerializationContext;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.ValueSerializer;
import tools.jackson.databind.module.SimpleModule;

/**
 * The only bridge between kernel types and JSON (08 §3): wire enums by {@code wire()}, typed ids as their hex,
 * age groups by their wire value, numbers as JS renders them ({@code 9} not {@code 9.0}; NaN and Infinity as
 * {@code null}), instants as {@code Date#toJSON} does. The kernel itself has no Jackson dependency.
 */
public final class KernelJacksonModule extends SimpleModule {

    public KernelJacksonModule() {
        super("mallakhamb-kernel");
        addSerializer(WireEnum.class, new ValueSerializer<WireEnum>() {
            @Override
            public void serialize(WireEnum value, JsonGenerator gen, SerializationContext ctxt) {
                gen.writeString(value.wire());
            }
        });
        addSerializer(EntityId.class, new ValueSerializer<EntityId>() {
            @Override
            public void serialize(EntityId value, JsonGenerator gen, SerializationContext ctxt) {
                gen.writeString(value.value());
            }
        });
        addSerializer(AgeGroup.class, new ValueSerializer<AgeGroup>() {
            @Override
            public void serialize(AgeGroup value, JsonGenerator gen, SerializationContext ctxt) {
                gen.writeString(value.wire());
            }
        });
        addSerializer(DisplayForm.class, new ValueSerializer<DisplayForm>() {
            @Override
            public void serialize(DisplayForm value, JsonGenerator gen, SerializationContext ctxt) {
                gen.writeString(
                        value.value() instanceof CompetitionType type
                                ? type.display()
                                : value.value().wire());
            }
        });
        ValueSerializer<Double> number = new ValueSerializer<>() {
            @Override
            public void serialize(Double value, JsonGenerator gen, SerializationContext ctxt) {
                String json = JsNumber.toJson(value);
                if (json.equals("null")) {
                    gen.writeNull();
                } else {
                    gen.writeNumber(json);
                }
            }
        };
        addSerializer(Double.class, number);
        addSerializer(double.class, number);
        addSerializer(Instant.class, new ValueSerializer<Instant>() {
            @Override
            public void serialize(Instant value, JsonGenerator gen, SerializationContext ctxt) {
                gen.writeString(JsDate.toJson(value));
            }
        });
        // BSON values off a lean read, as res.json writes them: an ObjectId's toJSON is its hex, a Date's toISOString
        addSerializer(org.bson.types.ObjectId.class, new ValueSerializer<org.bson.types.ObjectId>() {
            @Override
            public void serialize(org.bson.types.ObjectId value, JsonGenerator gen, SerializationContext ctxt) {
                gen.writeString(value.toHexString());
            }
        });
        addSerializer(java.util.Date.class, new ValueSerializer<java.util.Date>() {
            @Override
            public void serialize(java.util.Date value, JsonGenerator gen, SerializationContext ctxt) {
                gen.writeString(JsDate.toJson(value.toInstant()));
            }
        });

        for (Class<? extends WireEnum> type : wireEnumTypes()) {
            addWireEnumDeserializer(type);
        }
        for (Class<?> type : EntityId.class.getPermittedSubclasses()) {
            addIdDeserializer(type);
        }
        addDeserializer(AgeGroup.class, new ValueDeserializer<AgeGroup>() {
            @Override
            public AgeGroup deserialize(JsonParser p, DeserializationContext ctxt) {
                return AgeGroup.category(p.getString()); // the wider pattern; request records narrow it to entry
            }
        });
    }

    /** The kernel vocabulary plus the platform's own wire enums. */
    static List<Class<? extends WireEnum>> wireEnumTypes() {
        List<Class<? extends WireEnum>> all = new ArrayList<>(VocabularyTypes.ALL);
        all.addAll(List.of(ErrorCode.class, ErrorDetailValue.class, RealtimeEvent.class));
        return List.copyOf(all);
    }

    private <T extends WireEnum> void addWireEnumDeserializer(Class<T> type) {
        MethodHandle fromWire = staticFactory(type, "fromWire");
        addDeserializer(type, new ValueDeserializer<T>() {
            @Override
            public T deserialize(JsonParser p, DeserializationContext ctxt) {
                return invoke(fromWire, type, p.getString());
            }
        });
    }

    @SuppressWarnings("unchecked")
    private <T> void addIdDeserializer(Class<?> raw) {
        Class<T> type = (Class<T>) raw;
        MethodHandle of = staticFactory(type, "of");
        addDeserializer(type, new ValueDeserializer<T>() {
            @Override
            public T deserialize(JsonParser p, DeserializationContext ctxt) {
                return invoke(of, type, p.getString());
            }
        });
    }

    private static MethodHandle staticFactory(Class<?> type, String name) {
        try {
            return MethodHandles.publicLookup().findStatic(type, name, MethodType.methodType(type, String.class));
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(type.getSimpleName() + " has no static " + name + "(String)", e);
        }
    }

    private static <T> T invoke(MethodHandle factory, Class<T> type, String value) {
        try {
            return type.cast(factory.invoke(value));
        } catch (RuntimeException e) {
            throw e; // UnknownWireValueException / InvalidEntityIdException: the platform maps them to Node's error
        } catch (Throwable e) {
            throw new IllegalStateException(e);
        }
    }
}
