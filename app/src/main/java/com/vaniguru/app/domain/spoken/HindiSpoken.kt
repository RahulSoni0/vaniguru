package com.vaniguru.app.domain.spoken

import com.vaniguru.app.domain.SpokenStrings

/** Hindi in Devanagari. [U] native review pending (as before revision 2). */
internal val HindiSpoken = SpokenStrings(
    intro = "नमस्ते! मैं वाणीगुरु हूँ, आपका ऑफ़लाइन AI ट्यूटर। कक्षा 6 से 12 तक, हर विषय के सवाल का जवाब NCERT " +
        "किताबों से मिलेगा, बिना इंटरनेट के। {how} टीचर हैं तो पाठ की तैयारी भी यहीं कीजिए। अभ्यास के लिए बोलिए: " +
        "वाइवा लो। यहाँ कुछ भी सेव नहीं होता। जैसे पूछिए: {example}",
    howMicOn = "बस माइक दबाइए और अपनी भाषा में बोलकर पूछिए।",
    howMicOff = "माइक बंद है, तो नीचे का सवाल दबाइए।",
    exampleDefault = "ओम का नियम क्या है?",
    newSession = "नया सेशन। ",
    plain = "माइक दबाकर सवाल पूछिए।",
    plainMicOff = "माइक बंद है, नीचे का सवाल दबाइए।",
    noise = "थोड़ा शोर आ रहा है, माइक पास लाकर फिर से बोलिए।",
    vague = "कौन सा टॉपिक? ओम का नियम, प्रकाश संश्लेषण, या पाइथागोरस?",
    offlineLive = "मैं ऑफ़लाइन हूँ, इसलिए आज की तारीख, मौसम, स्कोर या समाचार नहीं बता सकता। " +
        "पढ़ाई का कोई भी सवाल पूछिए।",
    outOfSyllabus = "यह मेरी किताबों में नहीं है। कक्षा 6 से 12 की किसी भी किताब से पूछिए।",
    micDenied = "माइक की अनुमति बंद है। फ़ोन की सेटिंग्स में ऐप्स, फिर वाणीगुरु, " +
        "फिर परमिशन में जाकर माइक्रोफ़ोन चालू कीजिए। " +
        "तब तक नीचे दिए गए सवाल दबाकर देख सकते हैं।",
    followUpNotHeard = "कोई बात नहीं, सुन नहीं पाई। जब तैयार हों, माइक दबाइए।",
    vivaIntro = "चलिए, {topic} का वाइवा शुरू करते हैं। {total} सवाल होंगे।",
    vivaCorrect = "बिल्कुल सही!",
    vivaIncorrect = "चलिए साथ में देखते हैं: {answer}",
    ordinals = listOf("पहला सवाल।", "दूसरा सवाल।", "तीसरा सवाल।", "चौथा सवाल।", "पाँचवाँ सवाल।"),
    questionN = "सवाल {n}।",
    scoreAll = "सब सही! बहुत बढ़िया।",
    scoreSome = "{total} में से {score} सही। जो छूट गए, उनके जवाब कार्ड पर हैं।",
    scoreNone = "कोई बात नहीं, जवाब कार्ड पर हैं। एक बार चैप्टर फिर पढ़िए।",
    namePrefix = "{name}, ",
    askName = "वाइवा शुरू करते हैं! आपका नाम क्या है?",
    askNameAgain = "नाम फिर से बोलिए, या स्किप दबाइए।",
    askClass = "ठीक है, {name}। आप कौन सी क्लास में हो?",
    askClassNoName = "आप कौन सी क्लास में हो?",
    askSubject = "कौन सा विषय?",
    askChapter = "कौन सा चैप्टर?",
    offerChapter = "{chapter} पर वाइवा करें?",
    chapterNotFound = "यह चैप्टर नहीं मिला, लिस्ट से चुनिए।",
    chapterNoText = "इस चैप्टर का टेक्स्ट मेरे पास नहीं है। लिस्ट से चुनिए।",
    classEmpty = "इस क्लास की किताबें मेरे पास नहीं हैं। दूसरी क्लास चुनिए।",
    vivaCancelled = "ठीक है, वाइवा बंद।",
    okName = "ठीक है {name}।",
    ok = "ठीक है।",
    vivaGenerating = "{lead} {chapter}। {total} सवाल आ रहे हैं।",
    vivaNoQuestions = "इस चैप्टर से अभी सवाल नहीं बन पाए। दूसरा चैप्टर चुनिए।",
    vivaNeedsModel = "इसके लिए AI मॉडल चाहिए। नीचे का टॉपिक चुनिए।",
    teacherList = "क्लास से पूछने के लिए {total} सवाल।",
    answerWord = "जवाब",
    starterOhm = "ओम का नियम क्या है?",
    starterPlants = "पौधे खाना कैसे बनाते हैं?",
    starterViva = "वाइवा लो",
    starterVillage = "प्रकाश संश्लेषण को गाँव के उदाहरण से कैसे समझाऊँ?",
    starterClassViva = "कक्षा {grade} के लिए वाइवा",
    askTheClassLead = "क्लास से पूछिए:",
    subjects = mapOf(
        "Science" to "विज्ञान", "Mathematics" to "गणित", "Social Science" to "सामाजिक विज्ञान", "English" to "अंग्रेज़ी",
        "Hindi" to "हिंदी", "Physics" to "भौतिकी", "Chemistry" to "रसायन", "Biology" to "जीव विज्ञान",
        "Accountancy" to "लेखाशास्त्र", "Business Studies" to "व्यवसाय अध्ययन", "Economics" to "अर्थशास्त्र",
        "History" to "इतिहास", "Geography" to "भूगोल", "Political Science" to "राजनीति विज्ञान", "Sanskrit" to "संस्कृत",
    ),
)
