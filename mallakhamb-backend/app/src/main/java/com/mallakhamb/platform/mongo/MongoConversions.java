package com.mallakhamb.platform.mongo;

import com.mallakhamb.kernel.id.EntityId;
import com.mallakhamb.kernel.vocabulary.AgeGroup;
import com.mallakhamb.kernel.vocabulary.CompetitionType;
import com.mallakhamb.kernel.wire.DisplayForm;
import com.mallakhamb.kernel.wire.WireEnum;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.List;
import org.bson.types.ObjectId;
import org.springframework.core.convert.converter.Converter;
import org.springframework.core.convert.converter.ConverterFactory;
import org.springframework.data.convert.ReadingConverter;
import org.springframework.data.convert.WritingConverter;
import org.springframework.data.mongodb.core.convert.MongoCustomConversions;

/**
 * Kernel types as Mongoose stores them (08 §3, §4, §5): a wire enum as its wire string (never the Java name), a typed
 * id as an {@code ObjectId}, an age group as its string, and {@code DisplayForm<CompetitionType>} as the display
 * form ({@code scores.competitionType}). One pair per kind; no per-enum converter.
 */
public final class MongoConversions {

    private MongoConversions() {}

    public static MongoCustomConversions customConversions() {
        return new MongoCustomConversions(List.of(
                new WireEnumToString(),
                new StringToWireEnum(),
                new EntityIdToObjectId(),
                new ObjectIdToEntityId(),
                new AgeGroupToString(),
                new StringToAgeGroup(),
                new DisplayFormToString(),
                new StringToCompetitionTypeDisplay()));
    }

    @WritingConverter
    static final class WireEnumToString implements Converter<WireEnum, String> {
        @Override
        public String convert(WireEnum source) {
            return source.wire();
        }
    }

    @ReadingConverter
    @SuppressWarnings({"rawtypes", "unchecked"})
    static final class StringToWireEnum implements ConverterFactory<String, WireEnum> {
        @Override
        public <T extends WireEnum> Converter<String, T> getConverter(Class<T> targetType) {
            MethodHandle fromWire = factory(targetType, "fromWire");
            return source -> invoke(fromWire, targetType, source);
        }
    }

    @WritingConverter
    static final class EntityIdToObjectId implements Converter<EntityId, ObjectId> {
        @Override
        public ObjectId convert(EntityId source) {
            return new ObjectId(source.value());
        }
    }

    @ReadingConverter
    static final class ObjectIdToEntityId implements ConverterFactory<ObjectId, EntityId> {
        @Override
        public <T extends EntityId> Converter<ObjectId, T> getConverter(Class<T> targetType) {
            MethodHandle of = factory(targetType, "of");
            return source -> invoke(of, targetType, source.toHexString());
        }
    }

    @WritingConverter
    static final class AgeGroupToString implements Converter<AgeGroup, String> {
        @Override
        public String convert(AgeGroup source) {
            return source.wire();
        }
    }

    @ReadingConverter
    static final class StringToAgeGroup implements Converter<String, AgeGroup> {
        @Override
        public AgeGroup convert(String source) {
            return AgeGroup.category(source); // stored values were validated by Mongoose; the wider pattern reads both
        }
    }

    @WritingConverter
    @SuppressWarnings("rawtypes")
    static final class DisplayFormToString implements Converter<DisplayForm, String> {
        @Override
        public String convert(DisplayForm source) {
            return source.value() instanceof CompetitionType type ? type.display() : ((WireEnum) source.value()).wire();
        }
    }

    /** The only display-form field is {@code scores.competitionType}; read it with Node's toCompetitionTypeSlug rules. */
    @ReadingConverter
    @SuppressWarnings("rawtypes")
    static final class StringToCompetitionTypeDisplay implements Converter<String, DisplayForm> {
        @Override
        public DisplayForm convert(String source) {
            return new DisplayForm<>(CompetitionType.fromAny(source));
        }
    }

    private static MethodHandle factory(Class<?> type, String name) {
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
            throw e;
        } catch (Throwable e) {
            throw new IllegalStateException(e);
        }
    }
}
