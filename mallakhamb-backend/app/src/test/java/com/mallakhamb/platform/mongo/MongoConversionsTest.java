package com.mallakhamb.platform.mongo;

import static org.assertj.core.api.Assertions.assertThat;

import com.mallakhamb.kernel.id.PlayerId;
import com.mallakhamb.kernel.id.TeamId;
import com.mallakhamb.kernel.vocabulary.AgeGroup;
import com.mallakhamb.kernel.vocabulary.CompetitionType;
import com.mallakhamb.kernel.vocabulary.Gender;
import com.mallakhamb.kernel.vocabulary.JudgeSeat;
import com.mallakhamb.kernel.wire.DisplayForm;
import java.util.List;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.Test;
import org.springframework.data.mongodb.core.convert.MappingMongoConverter;
import org.springframework.data.mongodb.core.convert.MongoCustomConversions;
import org.springframework.data.mongodb.core.convert.NoOpDbRefResolver;
import org.springframework.data.mongodb.core.mapping.MongoMappingContext;

/** Kernel types written and read through Spring Data's real mapping converter, as Mongoose stores them. */
class MongoConversionsTest {

    record Sheet(
            TeamId team,
            List<PlayerId> players,
            JudgeSeat seat,
            Gender gender,
            AgeGroup ageGroup,
            CompetitionType type,
            DisplayForm<CompetitionType> competitionType) {}

    private static MappingMongoConverter converter() {
        MongoCustomConversions conversions = MongoConversions.customConversions();
        MongoMappingContext context = new MongoMappingContext();
        context.setSimpleTypeHolder(conversions.getSimpleTypeHolder());
        context.afterPropertiesSet();
        MappingMongoConverter converter = new MappingMongoConverter(NoOpDbRefResolver.INSTANCE, context);
        converter.setCustomConversions(conversions);
        converter.afterPropertiesSet();
        return converter;
    }

    @Test
    void writesWhatMongooseStoresAndReadsItBack() {
        String hex = "665f1c2e9b1e8a0012345678";
        Sheet sheet = new Sheet(
                TeamId.of(hex),
                List.of(PlayerId.of(hex)),
                JudgeSeat.SENIOR_JUDGE,
                Gender.FEMALE,
                AgeGroup.ALL_AGES,
                CompetitionType.COMPETITION_1,
                new DisplayForm<>(CompetitionType.COMPETITION_3));
        MappingMongoConverter converter = converter();
        Document stored = new Document();
        converter.write(sheet, stored);

        assertThat(stored.get("team")).isEqualTo(new ObjectId(hex));
        assertThat(stored.getList("players", Object.class)).containsExactly(new ObjectId(hex));
        assertThat(stored.get("seat")).isEqualTo("Senior Judge");
        assertThat(stored.get("gender")).isEqualTo("Female");
        assertThat(stored.get("ageGroup")).isEqualTo("AllAges");
        assertThat(stored.get("type")).isEqualTo("competition_1");
        assertThat(stored.get("competitionType")).isEqualTo("Competition III");

        assertThat(converter.read(Sheet.class, stored)).isEqualTo(sheet);
    }
}
