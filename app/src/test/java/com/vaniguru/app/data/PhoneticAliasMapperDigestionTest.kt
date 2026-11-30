package com.vaniguru.app.data

import org.junit.Assert.assertEquals
import org.junit.Test

class PhoneticAliasMapperDigestionTest {
    @Test fun stomachAcidQuestionIsDigestionNotAcids() =
        assertEquals("digestive_system", PhoneticAliasMapper.resolveTopicId("Pet mein khana pachane ke liye kaun sa acid hota hai?"))

    @Test fun plainAcidQuestionStaysAcids() =
        assertEquals("acids_bases_salts", PhoneticAliasMapper.resolveTopicId("Acid blue litmus ko kis rang mein badalta hai?"))
}
