package com.vaniguru.app.data.db

import com.vaniguru.app.domain.Topic
import com.vaniguru.app.domain.VivaQuestion

/**
 * The offline pack: 12 curated NCERT topics (docs/KRD.md §4.4). Pure Kotlin, no Android imports.
 *
 * Everything here is spoken aloud verbatim, so the text is natural Hinglish in Roman script
 * with no markdown and no symbols a TTS engine stumbles on. The one exception is the formula
 * `V = I × R` in the Ohm's Law explanation, which the KRD requires word for word.
 *
 * Invariants, enforced by NcertSeedDataTest:
 * - explanations are 35 to 50 words and carry an everyday analogy;
 * - every topic has exactly 3 viva questions with lower-case expected keywords;
 * - a teacher analogy is 110 to 150 words, then [DISCUSSION_MARKER], then exactly 2 questions;
 * - `keywords` holds only topic-specific terms, so a spoken answer such as "kam hoga" or
 *   "aadha" never resolves to a topic by accident.
 *
 * Expected keywords include Devanagari spellings because an hi-IN recogniser returns
 * "कम होगा" rather than "kam hoga".
 */
object NcertSeedData {

    /** Separates the analogy from its 2 classroom discussion questions in `teacherAnalogy`. */
    const val DISCUSSION_MARKER = "Ab class se poochiye."

    private const val FIRST_QUESTION_LABEL = "Pehla sawal:"
    private const val SECOND_QUESTION_LABEL = "Doosra sawal:"

    val topics: List<Topic> = listOf(
        ohmsLaw(),
        photosynthesis(),
        pythagorasTheorem(),
        fractionsDecimals(),
        acidsBasesSalts(),
        newtonsLaws(),
        linearEquations(),
        trigonometry(),
        lightReflectionRefraction(),
        digestiveSystem(),
        quadraticEquations(),
        cellStructure(),
    )

    val topicIds: List<String> = topics.map { it.id }

    fun byId(id: String): Topic? = topics.firstOrNull { it.id == id }

    private fun teacherScript(analogy: String, firstQuestion: String, secondQuestion: String): String =
        "$analogy $DISCUSSION_MARKER " +
            "$FIRST_QUESTION_LABEL $firstQuestion $SECOND_QUESTION_LABEL $secondQuestion"

    private fun ohmsLaw() = Topic(
        id = "ohms_law",
        grade = "9-10",
        subject = "Science",
        title = "Ohm's Law",
        keywords = "ohm ohms law niyam voltage current resistance resistor ampere pratirodh " +
            "vidyut dhara vibhavantar circuit bijli electricity",
        hinglishExplanation = "Ohm's Law kehta hai ki voltage, current aur resistance ka rishta " +
            "V = I × R hota hai. Paani ke pipe ko socho—voltage pressure hai, current bahav, " +
            "aur resistance rukawat. Pressure badhao toh bahav badhta hai, rukawat badhao toh " +
            "bahav kam ho jata hai.",
        socraticQuestion = "Ab batao, agar resistance double ho jaye toh current badhega ya kam hoga?",
        socraticExpectedKeywords = listOf(
            "kam", "kum", "decrease", "aadha", "adha", "half", "ghat", "less", "reduce",
            "कम", "आधा", "घट", "हाफ",
        ),
        socraticPraise = "Bilkul sahi! Voltage wahi rahe aur resistance double ho jaye, toh current " +
            "aadha ho jata hai. Jaise 12 volt par 2 ohm se 6 ampere behta hai, aur 4 ohm se sirf " +
            "3 ampere. Chaho toh ek numerical example pooch lo, saath mein hal karenge.",
        socraticCorrection = "Koi baat nahi, dhyan se dekhte hain. Voltage wahi rahe toh current aur " +
            "resistance ulte chalte hain. Ek badhta hai toh doosra ghatta hai. Pipe mein rukawat " +
            "double karo toh paani ka bahav aadha reh jata hai. Isliye resistance double hone " +
            "par current aadha, yaani kam ho jata hai.",
        vivaQuestions = listOf(
            VivaQuestion(
                question = "Current ki unit kya hoti hai?",
                expectedKeywords = listOf("ampere", "ampear", "ampiyar", "ampiar", "एम्पियर", "एंपियर", "ऐम्पियर"),
                answer = "Current ki unit ampere hoti hai.",
            ),
            VivaQuestion(
                question = "Circuit mein current naapne wale yantra ko kya kehte hain?",
                expectedKeywords = listOf("ammeter", "ameter", "ammetre", "amitar", "एमीटर", "अमीटर", "ऐमीटर"),
                answer = "Current naapne wale yantra ko ammeter kehte hain.",
            ),
            VivaQuestion(
                question = "Agar voltage 10 volt ho aur resistance 5 ohm, toh current kitna hoga?",
                expectedKeywords = listOf("2", "do", "two", "दो", "२"),
                answer = "10 volt ko 5 ohm se bhaag do, toh current 2 ampere aata hai.",
            ),
        ),
        teacherAnalogy = teacherScript(
            analogy = "Bachchon ko gaon ki paani ki tanki yaad dilaiye. Tanki jitni oonchai par hoti " +
                "hai, nal mein paani utne hi zor se aata hai. Yeh zor voltage hai. Pipe mein behta " +
                "hua paani current hai. Ab socho pipe patla ho ya usme kachra phans jaye, toh paani " +
                "dheere aata hai. Yeh rukawat resistance hai. Tanki oonchi karo toh bahav badhta hai, " +
                "pipe patla karo toh bahav ghatta hai. Bijli ke taar mein bhi yahi hota hai. Battery " +
                "tanki hai, taar pipe hai, aur bulb ka patla taar rukawat hai. Isi rishte ko Ohm's " +
                "Law kehte hain: voltage barabar current guna resistance. Rukawat double ho aur zor " +
                "wahi rahe, toh bahav aadha reh jata hai.",
            firstQuestion = "Tanki aur oonchi kar dein, toh nal ke bahav par kya asar hoga?",
            secondQuestion = "Lamba aur patla pipe lagane par paani dheere kyon aata hai?",
        ),
    )

    private fun photosynthesis() = Topic(
        id = "photosynthesis",
        grade = "7-10",
        subject = "Science",
        title = "Photosynthesis",
        keywords = "photosynthesis sanshleshan paudha paudhe paudhon plant plants patti leaf leaves " +
            "chlorophyll parnharit dhoop sunlight carbon dioxide oxygen glucose stomata",
        hinglishExplanation = "Photosynthesis woh prakriya hai jisme hare paudhe dhoop, paani aur " +
            "carbon dioxide se apna khana, yaani glucose, banate hain aur oxygen chhodte hain. " +
            "Patti ko paudhe ki rasoi samjho. Dhoop chulhe ki aag hai, paani aur hawa kachcha " +
            "saaman, aur chlorophyll rasoiya.",
        socraticQuestion = "Ab batao, patti mein woh kaunsi hari cheez hai jo dhoop ki urja ko pakadti hai?",
        socraticExpectedKeywords = listOf(
            "chlorophyll", "chlorofil", "chlorophil", "klorofil", "clorophyll", "parnharit",
            "क्लोरोफिल", "क्लोरोफ़िल", "पर्णहरित",
        ),
        socraticPraise = "Shabash, bilkul sahi! Chlorophyll hi patti ko hara rang deta hai aur dhoop " +
            "ki urja ko pakadta hai. Isi urja se paani aur carbon dioxide milkar glucose bante hain.",
        socraticCorrection = "Koi baat nahi. Patti ka hara rang chlorophyll se aata hai. Yahi " +
            "chlorophyll dhoop ki urja ko pakadta hai, jaise tawa aag ki garmi pakadta hai. Uske " +
            "bina paudha apna khana nahi bana sakta.",
        vivaQuestions = listOf(
            VivaQuestion(
                question = "Photosynthesis ke liye paudhe hawa se kaunsi gas lete hain?",
                expectedKeywords = listOf("carbon", "co2", "karbon", "कार्बन"),
                answer = "Paudhe hawa se carbon dioxide gas lete hain.",
            ),
            VivaQuestion(
                question = "Photosynthesis mein patti se kaunsi gas bahar nikalti hai?",
                expectedKeywords = listOf("oxygen", "oxijan", "oxigen", "ऑक्सीजन", "आक्सीजन", "ऑक्सिजन"),
                answer = "Photosynthesis mein patti se oxygen gas nikalti hai.",
            ),
            VivaQuestion(
                question = "Paudhe photosynthesis se jo meetha khana banate hain, uska naam kya hai?",
                expectedKeywords = listOf("glucose", "glukose", "glucos", "glukos", "ग्लूकोज", "ग्लूकोस", "ग्लूकोज़"),
                answer = "Paudhe glucose banate hain, jo baad mein starch ban kar jama hota hai.",
            ),
        ),
        teacherAnalogy = teacherScript(
            analogy = "Bachchon se kahiye ki har hari patti ek chhoti rasoi hai. Rasoi mein khana " +
                "pakane ke liye chulha chahiye, aur paudhe ka chulha suraj ki dhoop hai. Jaise gas " +
                "ki lau ke bina roti nahi sikti, waise dhoop ke bina patti khana nahi bana sakti. " +
                "Jadein kuen ki balti jaisi hain, jo mitti se paani kheenchkar tane ke raste " +
                "patti tak pahunchati hain. Patti ke chhote chhed hawa se carbon " +
                "dioxide lete hain. Yeh dono kachcha saaman hain. Patti ka hara chlorophyll rasoiya " +
                "hai, jo dhoop ki aanch par paani aur carbon dioxide ko pakakar glucose banata hai. " +
                "Jaise rasoi se bhaap nikalti hai, waise patti se oxygen nikalti hai, jisse hum " +
                "saans lete hain.",
            firstQuestion = "Gamle ko kai din andhere kamre mein rakhein, toh paudha kamzor kyon pad jayega?",
            secondQuestion = "Paudhe ki rasoi mein jadon, patti aur dhoop ka kya kaam hai?",
        ),
    )

    private fun pythagorasTheorem() = Topic(
        id = "pythagoras_theorem",
        grade = "7-10",
        subject = "Math",
        title = "Pythagoras Theorem",
        keywords = "pythagoras pythagorean theorem pramey samkon tribhuj triangle hypotenuse karn baudhayan",
        hinglishExplanation = "Pythagoras Theorem kehta hai ki samkon tribhuj mein sabse lambi bhuja, " +
            "yaani hypotenuse, ka square baaki do bhujaon ke square ke jod ke barabar hota hai. " +
            "Deewar se tiki seedhi socho. Zameen par doori 3 meter, deewar par unchai 4 meter, toh " +
            "seedhi 5 meter lambi.",
        socraticQuestion = "Ab batao, agar do chhoti bhujayein 6 aur 8 hon, toh hypotenuse kitna hoga?",
        socraticExpectedKeywords = listOf("10", "das", "dus", "ten", "दस", "१०"),
        socraticPraise = "Bahut badhiya! 6 ka square 36, 8 ka square 64, dono ka jod 100, aur 100 ka " +
            "square root 10. Aapne theorem bilkul sahi lagaya.",
        socraticCorrection = "Koi baat nahi, saath mein karte hain. 6 ka square 36 hai aur 8 ka " +
            "square 64. Dono ko jodo toh 100 aata hai. 100 ka square root 10 hota hai, isliye " +
            "hypotenuse 10 hai.",
        vivaQuestions = listOf(
            VivaQuestion(
                question = "Samkon tribhuj ki sabse lambi bhuja ko kya kehte hain?",
                expectedKeywords = listOf(
                    "hypotenuse", "hypotenus", "hypotenous", "haipotenuse", "karn",
                    "कर्ण", "हाइपोटेन्यूज", "हाइपोटेन्यूस",
                ),
                answer = "Sabse lambi bhuja ko hypotenuse ya karn kehte hain.",
            ),
            VivaQuestion(
                question = "Samkon tribhuj mein samkon kitne degree ka hota hai?",
                expectedKeywords = listOf("90", "nabbe", "ninety", "नब्बे", "९०"),
                answer = "Samkon 90 degree ka hota hai.",
            ),
            VivaQuestion(
                question = "Agar do chhoti bhujayein 3 aur 4 hon, toh hypotenuse kitna hoga?",
                expectedKeywords = listOf("5", "paanch", "panch", "five", "पांच", "पाँच", "५"),
                answer = "9 aur 16 ka jod 25 hai, aur uska square root 5, isliye hypotenuse 5 hai.",
            ),
        ),
        teacherAnalogy = teacherScript(
            analogy = "Bachchon ko raj mistri ka tareeka bataiye. Makaan ki neev mein kona bilkul " +
                "seedha, yaani 90 degree ka, banana ho toh mistri ek rassi leta hai. Kone se ek " +
                "deewar ki taraf 3 haath naapkar nishaan lagata hai, aur doosri deewar ki taraf 4 " +
                "haath. Agar dono nishaano ke beech ki tirchhi doori theek 5 haath aaye, toh kona " +
                "pakka samkon hai. Wajah yeh hai ki 3 ka square 9, 4 ka square 16, aur dono ka jod " +
                "25, jo 5 ka square hai. Yahi Pythagoras Theorem hai. Khet mein bhi dekhiye. 30 " +
                "kadam lambe aur 40 kadam chaude khet ko kone se kone tak tirchha paar karein, toh " +
                "sirf 50 kadam chalna padta hai.",
            firstQuestion = "Agar tirchhi doori 5 haath se zyada aaye, toh kona kaisa hoga?",
            secondQuestion = "6 aur 8 haath naapein, toh tirchhi doori kitni honi chahiye?",
        ),
    )

    private fun fractionsDecimals() = Topic(
        id = "fractions_decimals",
        grade = "6-7",
        subject = "Math",
        title = "Fractions and Decimals",
        keywords = "fraction fractions bhinn decimal decimals dashamlav numerator denominator ansh",
        hinglishExplanation = "Fraction yaani poori cheez ka barabar hissa. Ek roti ke 4 barabar " +
            "tukde karo aur 1 lo, toh woh ek chauthai hai. Neeche ka denominator kul tukde " +
            "batata hai, upar ka numerator liye hue tukde. Decimal usi hisse ko point se likhta " +
            "hai, jaise aadha yaani zero point five.",
        socraticQuestion = "Ab batao, ek roti ke 4 barabar tukdon mein se 2 kha liye, toh kitni roti khayi?",
        socraticExpectedKeywords = listOf(
            "aadha", "aadhi", "adha", "adhi", "half", "do chauthai", "point five", "point 5",
            "आधा", "आधी", "हाफ", "दो चौथाई",
        ),
        socraticPraise = "Sahi jawab! 4 mein se 2 tukde yaani do chauthai, aur do chauthai aadhe ke " +
            "barabar hota hai. Decimal mein ise zero point five likhte hain.",
        socraticCorrection = "Koi baat nahi. 4 tukdon mein se 2 liye toh fraction hua do chauthai. " +
            "Upar aur neeche dono ko 2 se bhaag do toh ek bata do bachta hai, yaani aadhi roti. " +
            "Decimal mein yeh zero point five hai.",
        vivaQuestions = listOf(
            VivaQuestion(
                question = "Fraction mein neeche likhi sankhya ko kya kehte hain?",
                expectedKeywords = listOf(
                    "denominator", "dinominator", "denominater", "har",
                    "हर", "डिनॉमिनेटर", "डिनोमिनेटर",
                ),
                answer = "Neeche likhi sankhya ko denominator ya har kehte hain.",
            ),
            VivaQuestion(
                question = "Ek chauthai aur aadhe mein se bada kaun hai?",
                expectedKeywords = listOf("aadha", "aadhe", "adha", "adhe", "half", "आधा", "आधे", "हाफ"),
                answer = "Aadha bada hai, kyonki aadhe mein do chauthai hote hain.",
            ),
            VivaQuestion(
                question = "Decimal mein point ke theek baad wala sthaan kiska hota hai?",
                expectedKeywords = listOf(
                    "dasva", "daswa", "dasve", "daswe", "tenth", "dashansh",
                    "दसवां", "दसवाँ", "दसवें", "दशांश",
                ),
                answer = "Point ke theek baad dasvaan sthaan hota hai, yaani tenths.",
            ),
        ),
        teacherAnalogy = teacherScript(
            analogy = "Rasoi ki roti se shuru kijiye. Ek roti ko beech se todo toh do barabar tukde " +
                "bante hain, har tukda aadha, yaani ek bata do. Aadhe ko phir todo toh chaar tukde, " +
                "har tukda ek chauthai. Bachchon ko dikhaiye ki do chauthai milkar wapas aadhi roti " +
                "ban jate hain. Neeche ki sankhya batati hai ki roti ke kul kitne barabar tukde hue, " +
                "aur upar ki sankhya batati hai ki humne kitne liye. Ab decimal ke liye paise ka " +
                "udaharan dijiye. Bachche jaante hain ki ek rupaye mein 100 paise hote hain. 50 paise aadha rupaya hai, " +
                "jise zero point five zero rupaye likhte hain. 25 paise ek chauthai rupaya hai, " +
                "yaani zero point two five.",
            firstQuestion = "Teen chauthai roti aur aadhi roti mein se badi kaunsi hai?",
            secondQuestion = "75 paise ko rupaye mein decimal mein kaise likhenge?",
        ),
    )

    private fun acidsBasesSalts() = Topic(
        id = "acids_bases_salts",
        grade = "7-10",
        subject = "Science",
        title = "Acids, Bases and Salts",
        keywords = "acid acids base bases salt salts amla kshar lavan litmus neutralisation " +
            "neutralization antacid",
        hinglishExplanation = "Acid khatte hote hain, jaise nimbu aur imli. Base kadve aur " +
            "chikne hote hain, jaise sabun ka paani. Pehchan litmus se hoti hai. Acid neele litmus " +
            "ko laal karta hai, base laal ko neela. Dono milkar ek doosre ka asar kaat dete hain " +
            "aur namak aur paani bante hain.",
        socraticQuestion = "Ab batao, nimbu ka ras neele litmus paper ko kis rang ka kar dega?",
        socraticExpectedKeywords = listOf("laal", "lal", "red", "लाल", "रेड"),
        socraticPraise = "Ekdum sahi! Nimbu mein citric acid hota hai, aur har acid neele litmus ko " +
            "laal kar deta hai. Sabun ka paani iska ulta karta hai, laal litmus ko neela.",
        socraticCorrection = "Koi baat nahi. Nimbu khatta hai kyonki usme citric acid hota hai. Acid " +
            "ki pehchan yahi hai ki woh neele litmus ko laal kar deta hai. Base iska ulta karta " +
            "hai, laal ko neela.",
        vivaQuestions = listOf(
            VivaQuestion(
                question = "Acid aur base milkar namak aur paani banate hain. Is kriya ko kya kehte hain?",
                expectedKeywords = listOf(
                    "neutral", "nutral", "newtral", "udasin", "udaseen",
                    "न्यूट्रल", "उदासीन",
                ),
                answer = "Is kriya ko neutralisation, yaani udaseenikaran, kehte hain.",
            ),
            VivaQuestion(
                question = "Shuddh paani ka pH maan kitna hota hai?",
                expectedKeywords = listOf("7", "saat", "seven", "सात", "७"),
                answer = "Shuddh paani ka pH maan 7 hota hai, yaani woh neutral hai.",
            ),
            VivaQuestion(
                question = "Pet ki acidity mein antacid dete hain. Antacid acid hota hai ya base?",
                expectedKeywords = listOf("base", "bese", "kshar", "kshaar", "alkali", "बेस", "क्षार"),
                answer = "Antacid ek base hota hai, jo pet ke zyada acid ka asar kaat deta hai.",
            ),
        ),
        teacherAnalogy = teacherScript(
            analogy = "Bachchon se kahiye ki rasoi hi unki pehli prayogshala hai. Nimbu, imli, dahi " +
                "aur sirka khatte hote hain, kyonki in sab mein acid hota hai. Sabun aur khane ka " +
                "soda chikne aur kadve hote hain, yeh base hain. Rasoi ki haldi ek desi indicator hai. Safed " +
                "kapde par haldi ka daag ho aur us par sabun ragdo, toh daag laal ho jata hai, " +
                "kyonki sabun base hai. Acid aur base ek doosre ka asar kaat dete hain aur namak aur " +
                "paani banate hain. Isiliye cheenti ke kaatne par, jisme formic acid hota hai, geela " +
                "khane ka soda lagate hain. Aur jab khet ki mitti zyada khatti ho jaye, toh kisan " +
                "usme chuna milata hai.",
            firstQuestion = "Haldi ka daag sabun lagane par laal kyon ho jata hai?",
            secondQuestion = "Khatti mitti mein kisan chuna kyon milata hai?",
        ),
    )

    private fun newtonsLaws() = Topic(
        id = "newtons_laws",
        grade = "9",
        subject = "Science",
        title = "Newton's Laws of Motion",
        keywords = "newton newtons law laws niyam motion gati force inertia jadatva acceleration " +
            "tvaran momentum samveg",
        hinglishExplanation = "Newton ke teen niyam hain. Pehla, koi cheez tab tak ruki ya chalti " +
            "rehti hai jab tak bahar se force na lage. Doosra, force barabar mass guna " +
            "acceleration. Teesra, har action ka barabar aur ulta reaction. Jaise bus achanak " +
            "chale toh hum peeche jhukte hain, yahi inertia hai.",
        socraticQuestion = "Ab batao, chalti bus achanak brake lagaye toh sawari aage jhukti hai ya peeche?",
        socraticExpectedKeywords = listOf(
            "aage", "aagey", "forward", "saamne", "samne", "आगे", "सामने", "फॉरवर्ड",
        ),
        socraticPraise = "Bilkul sahi! Brake lagne par bus ruk jati hai, par hamara shareer inertia " +
            "ki wajah se aage chalta rehna chahta hai. Yahi Newton ka pehla niyam hai.",
        socraticCorrection = "Koi baat nahi. Bus ke saath hamara shareer bhi aage chal raha hota hai. " +
            "Brake lagne par bus rukti hai, par shareer inertia ki wajah se chalta rehna chahta " +
            "hai. Isliye hum aage ki taraf jhukte hain.",
        vivaQuestions = listOf(
            VivaQuestion(
                question = "Newton ke pehle niyam ko aur kis naam se jaante hain?",
                expectedKeywords = listOf(
                    "inertia", "inersia", "inarsia", "jadatva", "jadatv",
                    "इनर्शिया", "इनरशिया", "जड़त्व",
                ),
                answer = "Pehle niyam ko inertia ka niyam, yaani jadatva ka niyam, kehte hain.",
            ),
            VivaQuestion(
                question = "Force nikalne ke liye mass ko kisse guna karte hain?",
                expectedKeywords = listOf(
                    "acceleration", "accelaration", "akseleration", "tvaran", "twaran",
                    "एक्सीलरेशन", "एक्सेलरेशन", "त्वरण",
                ),
                answer = "Force barabar mass guna acceleration, yaani tvaran.",
            ),
            VivaQuestion(
                question = "Force ki SI unit kya hai?",
                expectedKeywords = listOf("newton", "nyuton", "niutan", "newtan", "न्यूटन"),
                answer = "Force ki SI unit newton hai.",
            ),
        ),
        teacherAnalogy = teacherScript(
            analogy = "Bachchon ko bailgadi aur naav ke udaharan dijiye. Bailgadi khadi ho aur bail " +
                "achanak chal padein, toh upar baithe log peeche ki taraf jhuk jate hain. Unka " +
                "shareer apni jagah par hi ruka rehna chahta hai. Yeh pehla niyam hai, jise inertia kehte hain. Ab " +
                "khali thela aur anaaj se bhara thela socho. Barabar zor lagane par khali thela tez " +
                "bhaagta hai aur bhara thela bahut dheere. Yahi doosra niyam hai, yaani force barabar mass guna " +
                "acceleration. Teesre niyam ke liye talaab ki naav yaad dilaiye. Naav se kinare par " +
                "koodte waqt hum naav ko peeche dhakelte hain, aur naav hamein aage dhakelti hai. " +
                "Har action ka barabar aur ulta reaction hota hai.",
            firstQuestion = "Chalti bus se utarte waqt hum aage ki taraf kyon girte hain?",
            secondQuestion = "Bhari bori ko dhakelna halki bori se mushkil kyon hota hai?",
        ),
    )

    private fun linearEquations() = Topic(
        id = "linear_equations",
        grade = "8",
        subject = "Math",
        title = "Linear Equations in One Variable",
        keywords = "linear equation equations samikaran rekhik raikhik variable",
        hinglishExplanation = "Linear equation ek tarazu jaisa hai, jisme barabar ke nishaan ke dono " +
            "taraf wazan barabar rehta hai. Usme ek anjaan sankhya x hoti hai. Jo kaam ek " +
            "palde mein karo, wahi doosre mein karo. Jaise x plus 5 barabar 12. Dono taraf se 5 " +
            "ghatao, toh x barabar 7.",
        socraticQuestion = "Ab batao, agar 2 x barabar 10 ho, toh x kitna hoga?",
        socraticExpectedKeywords = listOf("5", "paanch", "panch", "five", "पांच", "पाँच", "५"),
        socraticPraise = "Shabash! Dono taraf ko 2 se bhaag diya toh x barabar 5 aaya. Jaanch bhi kar " +
            "lo. 2 guna 5 barabar 10, yaani tarazu barabar hai.",
        socraticCorrection = "Koi baat nahi. 2 x ka matlab hai 2 guna x. Tarazu barabar rakhne ke " +
            "liye dono taraf ko 2 se bhaag do. 10 bhaag 2 barabar 5, isliye x barabar 5 hai.",
        vivaQuestions = listOf(
            VivaQuestion(
                question = "Agar x plus 3 barabar 10 ho, toh x kitna hai?",
                expectedKeywords = listOf("7", "saat", "seven", "सात", "७"),
                answer = "Dono taraf se 3 ghatao, toh x barabar 7 aata hai.",
            ),
            VivaQuestion(
                question = "Linear equation mein variable ki sabse badi power, yaani ghaat, kitni hoti hai?",
                expectedKeywords = listOf("1", "ek", "one", "एक", "१"),
                answer = "Linear equation mein variable ki sabse badi power 1 hoti hai.",
            ),
            VivaQuestion(
                question = "Equation mein jis anjaan sankhya ko x se dikhate hain, use kya kehte hain?",
                expectedKeywords = listOf("variable", "veriable", "vairiable", "char", "चर", "वेरिएबल", "वैरिएबल"),
                answer = "Anjaan sankhya ko variable, yaani char, kehte hain.",
            ),
        ),
        teacherAnalogy = teacherScript(
            analogy = "Bachchon ko kirane ki dukaan ka tarazu dikhaiye. Equation ek tarazu hai aur " +
                "barabar ka nishaan uski dandi hai. Dukaandar ek palde mein 5 kilo ka baat rakhta " +
                "hai. Doosre palde mein cheeni ki ek thaili aur 2 kilo ka baat hai, aur tarazu " +
                "barabar hai. Thaili ka wazan hamein nahi pata, isliye use x maan lete hain. Toh " +
                "equation bani x plus 2 barabar 5. Ab dono paldon se 2 kilo hata do. Tarazu phir bhi " +
                "barabar rahega, aur thaili akeli 3 kilo ke saamne bachegi. Yaani x barabar 3 kilo. Poora niyam " +
                "bas itna hai. Jo kaam ek palde mein karo, wahi doosre mein bhi karo, taaki tarazu " +
                "hamesha barabar rahe.",
            firstQuestion = "Agar sirf ek palde se wazan hata dein, toh tarazu ka kya hoga?",
            secondQuestion = "x plus 4 barabar 9 ko tarazu se kaise hal karenge?",
        ),
    )

    private fun trigonometry() = Topic(
        id = "trigonometry",
        grade = "10",
        subject = "Math",
        title = "Trigonometry Basics",
        keywords = "trigonometry trikonmiti trigonometric sin cos tan sine cosine tangent theta",
        hinglishExplanation = "Trigonometry, yaani trikonmiti, samkon tribhuj ki bhujaon aur kono ka " +
            "rishta batati hai. Sin theta barabar saamne ki bhuja bhaag hypotenuse, cos theta " +
            "barabar paas ki bhuja bhaag hypotenuse, aur tan theta barabar saamne bhaag paas. " +
            "Deewar par tiki seedhi socho. Seedhi hypotenuse hai aur deewar saamne ki bhuja.",
        socraticQuestion = "Ab batao, tan theta nikalne ke liye saamne ki bhuja ko kis bhuja se bhaag dete hain?",
        socraticExpectedKeywords = listOf(
            "paas", "adjacent", "aadhar", "aadhaar", "bagal", "पास", "आधार", "एडजेसेंट", "बगल",
        ),
        socraticPraise = "Bahut khoob! Tan theta barabar saamne ki bhuja bhaag paas ki bhuja. Jaise " +
            "saamne ki bhuja 3 aur paas ki bhuja 4 ho, toh tan theta 3 bata 4 hota hai.",
        socraticCorrection = "Koi baat nahi. Tan theta mein saamne ki bhuja ko paas wali bhuja se " +
            "bhaag dete hain. Hypotenuse sin aur cos mein kaam aata hai. Yaad rakho, tan mein " +
            "saamne upar aur paas neeche.",
        vivaQuestions = listOf(
            VivaQuestion(
                question = "Sin 90 degree ka maan kitna hota hai?",
                expectedKeywords = listOf("1", "ek", "one", "एक", "१"),
                answer = "Sin 90 degree ka maan 1 hota hai.",
            ),
            VivaQuestion(
                question = "Sin 30 degree ka maan kitna hota hai?",
                expectedKeywords = listOf(
                    "aadha", "adha", "half", "ek bata do", "ek batey do", "one by two", "1 by 2",
                    "point five", "point 5", "आधा", "हाफ", "एक बटा दो",
                ),
                answer = "Sin 30 degree ka maan aadha, yaani ek bata do, hota hai.",
            ),
            VivaQuestion(
                question = "Tan theta paane ke liye sin theta ko kisse bhaag dete hain?",
                expectedKeywords = listOf("cos", "kos", "कॉस", "कोस", "कास"),
                answer = "Tan theta barabar sin theta bhaag cos theta.",
            ),
        ),
        teacherAnalogy = teacherScript(
            analogy = "Bachchon ko maidan mein le jaiye aur ped ki unchai bina chadhe naapna sikhaiye. " +
                "Dhoop mein ped, uski parchhai aur ped ki choti se parchhai ke sire tak ki rekha " +
                "milkar ek samkon tribhuj banate hain. Ped ki unchai saamne ki bhuja hai aur " +
                "parchhai paas ki bhuja. Tan theta barabar unchai bhaag parchhai. Jab suraj 45 " +
                "degree par hota hai, tab tan 45 barabar 1 hota hai, yaani unchai aur parchhai " +
                "barabar. Us samay bachche ki parchhai uski apni lambai jitni hoti hai. Bas usi " +
                "waqt ped ki parchhai kadmon se naap lo, wahi ped ki unchai hai. Isi tarah mistri " +
                "seedhi ka kon dekhkar batata hai ki seedhi deewar par kitni upar pahunchegi.",
            firstQuestion = "Subah parchhai lambi kyon hoti hai aur dopahar mein chhoti kyon?",
            secondQuestion = "Parchhai ped ki unchai ke barabar ho, toh suraj ka kon kitna hai?",
        ),
    )

    private fun lightReflectionRefraction() = Topic(
        id = "light_reflection_refraction",
        grade = "10",
        subject = "Science",
        title = "Light: Reflection and Refraction",
        keywords = "light reflection refraction paravartan apvartan mirror darpan lens concave " +
            "convex avtal uttal",
        hinglishExplanation = "Roshni jab chikni satah se takrakar laut aati hai, use reflection " +
            "kehte hain, jaise aaine mein chehra dikhna. Jab roshni ek madhyam se doosre mein " +
            "jaate hue mud jati hai, woh refraction hai. Paani ke gilas mein rakhi pencil isi " +
            "wajah se tedhi dikhti hai.",
        socraticQuestion = "Ab batao, paani se bhari balti mein pada sikka upar utha hua dikhta hai. " +
            "Yeh reflection hai ya refraction?",
        socraticExpectedKeywords = listOf(
            "refraction", "refrection", "refrakshan", "apvartan",
            "अपवर्तन", "रिफ्रैक्शन", "रिफ्रेक्शन",
        ),
        socraticPraise = "Sahi pakde! Roshni paani se hawa mein aate hue mud jati hai, isliye sikka " +
            "apni jagah se upar dikhta hai. Yahi refraction hai.",
        socraticCorrection = "Koi baat nahi. Reflection mein roshni takrakar wapas aati hai. Yahan " +
            "roshni paani se hawa mein nikalte hue mud rahi hai, isliye sikka upar dikhta hai. " +
            "Roshni ke is mudne ko refraction kehte hain.",
        vivaQuestions = listOf(
            VivaQuestion(
                question = "Roshni ka chikni satah se takrakar laut aana kya kehlata hai?",
                expectedKeywords = listOf(
                    "reflection", "riflection", "reflekshan", "paravartan",
                    "परावर्तन", "रिफ्लेक्शन",
                ),
                answer = "Roshni ke takrakar laut aane ko reflection, yaani paravartan, kehte hain.",
            ),
            VivaQuestion(
                question = "Gaadi ke side mirror mein kaunsa darpan lagta hai, concave ya convex?",
                expectedKeywords = listOf("convex", "konvex", "uttal", "उत्तल", "कॉन्वेक्स", "कान्वेक्स"),
                answer = "Side mirror mein convex darpan lagta hai, kyonki usme peeche ka bada hissa dikhta hai.",
            ),
            VivaQuestion(
                question = "Roshni sabse tez kisme chalti hai, hawa mein, paani mein ya kaanch mein?",
                expectedKeywords = listOf("hawa", "air", "vayu", "हवा", "वायु", "एयर"),
                answer = "In teeno mein roshni hawa mein sabse tez chalti hai.",
            ),
        ),
        teacherAnalogy = teacherScript(
            analogy = "Bachchon ko gaon ke talaab par le chaliye. Shaant paani mein ped aur aasman ki " +
                "tasveer dikhti hai, kyonki roshni paani ki chikni satah se takrakar laut aati hai. " +
                "Yeh reflection hai, jaise aaine mein hota hai. Ab paani mein ek seedhi lakdi " +
                "daaliye. Lakdi paani ki satah par tooti hui si dikhti hai, aur talaab ka tal asli " +
                "gehrai se kam gehra lagta hai. Yeh refraction hai. Roshni hawa se paani mein jaate " +
                "hue dheemi hokar mud jati hai. Samjhane ke liye bailgadi ka udaharan dijiye. Pakki " +
                "sadak se tirchhi hokar keechad mein utarti gadi ka jo pahiya pehle keechad mein " +
                "jata hai, woh dheema pad jata hai, aur gadi us taraf mud jati hai.",
            firstQuestion = "Talaab mein machhli asli jagah se upar kyon dikhti hai?",
            secondQuestion = "Hilte paani mein chehra saaf kyon nahi dikhta?",
        ),
    )

    private fun digestiveSystem() = Topic(
        id = "digestive_system",
        grade = "7-10",
        subject = "Science",
        title = "Human Digestive System",
        keywords = "digestive digestion pachan paachan aant intestine stomach amashay liver yakrit " +
            "laar saliva enzyme villi",
        hinglishExplanation = "Pachan tantra khane ko itne chhote tukdon mein todta hai ki khoon use " +
            "sokh sake. Ise aate ki chakki samjho. Munh mein daant khana peeste hain, pet ka hydrochloric acid " +
            "use galata hai, chhoti aant poshan sokhti hai, aur badi aant paani sokhkar bacha " +
            "hua bahar bhejti hai.",
        socraticQuestion = "Ab batao, pacha hua khana khoon mein sabse zyada kis ang mein sokha jata hai?",
        socraticExpectedKeywords = listOf(
            "chhoti aant", "choti aant", "chhoti ant", "choti ant", "chhoti aanth", "small intestine",
            "छोटी आंत", "छोटी आँत", "स्मॉल इंटेस्टाइन",
        ),
        socraticPraise = "Bilkul sahi! Chhoti aant ki deewar par ungli jaise villi hote hain, jo pache " +
            "hue khane ka poshan khoon mein sokh lete hain.",
        socraticCorrection = "Koi baat nahi. Pet mein khana galkar patla hota hai. Asli poshan chhoti aant " +
            "mein sokha jata hai, jahan ungli jaise villi use khoon tak pahunchate hain. Badi aant " +
            "bas paani sokhti hai.",
        vivaQuestions = listOf(
            VivaQuestion(
                question = "Khane ka pachan sabse pehle kahan shuru hota hai?",
                expectedKeywords = listOf("munh", "muh", "mooh", "mouth", "mukh", "मुंह", "मुँह", "मुख", "माउथ"),
                answer = "Pachan munh se hi shuru ho jata hai, jahan laar khane mein milti hai.",
            ),
            VivaQuestion(
                question = "Munh ki laar roti ke starch ko kisme badalti hai?",
                expectedKeywords = listOf(
                    "sugar", "shakkar", "sharkara", "cheeni", "chini", "maltose", "meetha",
                    "शुगर", "शक्कर", "शर्करा", "चीनी", "मीठा",
                ),
                answer = "Laar starch ko sugar, yaani sharkara, mein badal deti hai.",
            ),
            VivaQuestion(
                question = "Pitt ras, yaani bile, kaunsa ang banata hai?",
                expectedKeywords = listOf(
                    "liver", "livar", "yakrit", "kaleja", "jigar",
                    "लिवर", "लीवर", "यकृत", "कलेजा", "जिगर",
                ),
                answer = "Pitt ras liver, yaani yakrit, banata hai.",
            ),
        ),
        teacherAnalogy = teacherScript(
            analogy = "Bachchon ko rasoi mein sabzi banne ka poora safar yaad dilaiye. Pehle sabzi " +
                "kaati jati hai, yeh kaam munh mein daant karte hain. Laar use geela karti hai aur " +
                "roti ke starch ko meetha banana shuru kar deti hai. Phir khana bhojan nali se pet " +
                "mein jata hai. Pet ek kadhai jaisa hai, jahan acid aur pachak ras khane ko galakar " +
                "patla ghol bana dete hain. Chhoti aant ek lambi chhanni hai. Yahan liver ka pitt " +
                "ras aur pancreas ka ras milte hain, aur khane ka poshan chhankar khoon mein chala " +
                "jata hai. Badi aant bacha hua paani sokh leti hai. Jo kachra bachta hai, woh mal " +
                "ban kar shareer se bahar nikal jata hai.",
            firstQuestion = "Khana achhi tarah chabakar khana kyon zaroori hai?",
            secondQuestion = "Agar chhoti aant poshan na sokhe, toh shareer par kya asar hoga?",
        ),
    )

    private fun quadraticEquations() = Topic(
        id = "quadratic_equations",
        grade = "10",
        subject = "Math",
        title = "Quadratic Equations",
        keywords = "quadratic equation equations samikaran dwighat dvighat roots mool discriminant vivechak",
        hinglishExplanation = "Quadratic equation mein x ki sabse badi power 2 hoti hai, jaise " +
            "a x square plus b x plus c barabar zero. Iske do hal ho sakte hain, jinhe roots " +
            "kehte hain. Upar uchhali gend socho. Woh ek hi unchai par do baar hoti hai, chadhte " +
            "aur utarte hue.",
        socraticQuestion = "Ab batao, agar x square barabar 9 ho, toh x ke kaun kaun se do maan honge?",
        socraticExpectedKeywords = listOf("3", "teen", "three", "तीन", "३"),
        socraticPraise = "Shabash! x ka maan 3 bhi ho sakta hai aur minus 3 bhi, kyonki dono ka " +
            "square 9 hota hai. Isiliye quadratic equation ke do roots hote hain.",
        socraticCorrection = "Koi baat nahi. Socho kis sankhya ka square 9 hota hai. 3 guna 3 " +
            "barabar 9, aur minus 3 guna minus 3 bhi 9. Isliye x ke do maan hain, 3 aur minus 3.",
        vivaQuestions = listOf(
            VivaQuestion(
                question = "Quadratic equation mein x ki sabse badi power kitni hoti hai?",
                expectedKeywords = listOf("2", "do", "two", "दो", "२"),
                answer = "Quadratic equation mein x ki sabse badi power 2 hoti hai.",
            ),
            VivaQuestion(
                question = "Quadratic equation ke hal ko aur kya kehte hain?",
                expectedKeywords = listOf("root", "rut", "mool", "रूट", "मूल"),
                answer = "Quadratic equation ke hal ko roots, yaani mool, kehte hain.",
            ),
            VivaQuestion(
                question = "b square minus 4 a c ko kya kehte hain?",
                expectedKeywords = listOf(
                    "discriminant", "discriminent", "diskriminant", "vivechak",
                    "डिस्क्रिमिनेंट", "विवेचक",
                ),
                answer = "b square minus 4 a c ko discriminant, yaani vivechak, kehte hain.",
            ),
        ),
        teacherAnalogy = teacherScript(
            analogy = "Bachchon ko kisan ki kyari ka sawal dijiye. Kisan ko sabzi ki ek aayat kyari " +
                "banani hai, jiski lambai chaudai se 2 meter zyada ho aur kshetrafal 15 varg meter " +
                "ho. Chaudai hamein nahi pata, toh use x maan lo. Lambai hui x plus 2. Kshetrafal " +
                "barabar lambai guna chaudai, yaani x guna x plus 2 barabar 15. Ise kholo toh x " +
                "square plus 2 x minus 15 barabar zero banta hai. Yeh quadratic equation hai, " +
                "kyonki isme x ka square hai. Iske do hal nikalte hain, 3 aur minus 5. Chaudai " +
                "minus mein nahi ho sakti, isliye chaudai 3 meter aur lambai 5 meter hai. Jaanch " +
                "kar lo, 3 guna 5 barabar 15.",
            firstQuestion = "Is sawal mein minus 5 wala hal kyon chhod diya?",
            secondQuestion = "Lambai chaudai se 3 meter zyada ho, toh equation kaise badlegi?",
        ),
    )

    private fun cellStructure() = Topic(
        id = "cell_structure",
        grade = "8-9",
        subject = "Science",
        title = "Cell Structure and Organelles",
        keywords = "cell cells koshika organelle organelles nucleus kendrak mitochondria cytoplasm " +
            "membrane jhilli vacuole chloroplast ribosome",
        hinglishExplanation = "Cell, yaani koshika, jeevan ki sabse chhoti ikai hai, jaise eenton se " +
            "makaan banta hai. Cell ko ek chhota gaon samjho. Cell membrane gaon ki seema hai, " +
            "nucleus sarpanch hai jo saare kaam chalata hai, aur mitochondria bijli ghar hai jo " +
            "urja banata hai.",
        socraticQuestion = "Ab batao, cell ka kaunsa hissa sarpanch ki tarah saare kaam control karta hai?",
        socraticExpectedKeywords = listOf(
            "nucleus", "nuclius", "nukleus", "nyuklias", "kendrak",
            "न्यूक्लियस", "केंद्रक", "केन्द्रक",
        ),
        socraticPraise = "Ekdum sahi! Nucleus cell ka control centre hai. Usi mein DNA hota hai, " +
            "jisme cell ke saare kaamon ki jaankari likhi hoti hai.",
        socraticCorrection = "Koi baat nahi. Jaise sarpanch gaon ke faisle leta hai, waise hi nucleus " +
            "cell ke saare kaam control karta hai. Usi ke andar DNA hota hai.",
        vivaQuestions = listOf(
            VivaQuestion(
                question = "Cell ka powerhouse, yaani bijli ghar, kise kehte hain?",
                expectedKeywords = listOf(
                    "mitochondria", "mitokondria", "mitocondria", "mitochondrion", "sutrakanika",
                    "माइटोकॉन्ड्रिया", "माइटोकांड्रिया", "सूत्रकणिका",
                ),
                answer = "Cell ka powerhouse mitochondria hai, jo khane se urja banata hai.",
            ),
            VivaQuestion(
                question = "Kaunsi deewar sirf paudhon ki cell mein hoti hai, jaanwaron ki cell mein nahi?",
                expectedKeywords = listOf(
                    "cell wall", "wall", "bhitti", "koshika bhitti",
                    "वॉल", "वाल", "भित्ति",
                ),
                answer = "Cell wall, yaani koshika bhitti, sirf paudhon ki cell mein hoti hai.",
            ),
            VivaQuestion(
                question = "Paudhe ki cell mein hara rang kis organelle ki wajah se hota hai?",
                expectedKeywords = listOf(
                    "chloroplast", "kloroplast", "cloroplast", "harit lavak", "haritlavak",
                    "क्लोरोप्लास्ट", "हरित लवक", "हरितलवक",
                ),
                answer = "Hara rang chloroplast ki wajah se hota hai, jisme chlorophyll bhara hota hai.",
            ),
        ),
        teacherAnalogy = teacherScript(
            analogy = "Bachchon se kahiye ki har cell ek chhota gaon hai. Gaon ki seema par " +
                "chaukidar hota hai, jo tay karta hai kaun andar aayega aur kaun bahar. Cell " +
                "mein yeh kaam cell membrane karti hai. Paudhon ki cell ke bahar ek pakki " +
                "chaardeewari bhi hoti hai, jise cell wall kehte hain. Gaon ke beech panchayat ghar " +
                "hai, jahan sarpanch saare faisle leta hai. Cell ka sarpanch nucleus hai, aur usi " +
                "mein DNA hota hai. Mitochondria gaon ki aata chakki hai, jo khane se urja " +
                "nikalti hai. Vacuole paani ki tanki aur anaaj ka godaam hai. Paudhon ki cell mein " +
                "chloroplast rasoi ka kaam karta hai. Cytoplasm gaon ki zameen hai, jisme sab " +
                "basa hai.",
            firstQuestion = "Agar cell mein nucleus na ho, toh cell ka kya hoga?",
            secondQuestion = "Paudhe ki cell mein kaun se hisse jaanwar ki cell mein nahi hote?",
        ),
    )
}
