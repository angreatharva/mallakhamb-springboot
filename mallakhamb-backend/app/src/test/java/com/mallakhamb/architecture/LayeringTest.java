package com.mallakhamb.architecture;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

/** Rules from 04 §6. Gradle already keeps frameworks off the kernel and engines classpath; this catches the rest. */
@AnalyzeClasses(packages = "com.mallakhamb")
class LayeringTest {

    private static final String[] FRAMEWORKS = {
        "org.springframework..",
        "com.mongodb..",
        "org.bson..",
        "tools.jackson..",
        "com.fasterxml.jackson..",
        "io.netty.."
    };

    @ArchTest
    static final ArchRule kernelUsesOnlyTheJdk = noClasses()
            .that()
            .resideInAPackage("com.mallakhamb.kernel..")
            .should()
            .dependOnClassesThat()
            .resideInAnyPackage(FRAMEWORKS)
            .orShould()
            .dependOnClassesThat()
            .resideInAnyPackage("com.mallakhamb.engines..", "com.mallakhamb.platform..", "com.mallakhamb.modules..")
            .allowEmptyShould(true);

    @ArchTest
    static final ArchRule enginesUseOnlyTheKernel = noClasses()
            .that()
            .resideInAPackage("com.mallakhamb.engines..")
            .should()
            .dependOnClassesThat()
            .resideInAnyPackage(FRAMEWORKS)
            .orShould()
            .dependOnClassesThat()
            .resideInAnyPackage("com.mallakhamb.platform..", "com.mallakhamb.modules..")
            .allowEmptyShould(true);
}
