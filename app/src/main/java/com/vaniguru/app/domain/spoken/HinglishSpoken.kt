package com.vaniguru.app.domain.spoken

import com.vaniguru.app.domain.SpokenStrings

/** Hinglish: the reviewed master wording (docs/KRD.md §5, docs/REVAMP_SPEC.md §00.4, §00.7). */
internal val HinglishSpoken = SpokenStrings(
    intro = "Namaste! Main VaniGuru hoon, aapka offline AI tutor. Class 6 se 12 tak, har subject ke sawal ka " +
        "jawab NCERT kitaabon se milega, bina internet ke. {how} Teacher hain toh lesson ki taiyaari bhi yahin " +
        "kijiye. Practice ke liye boliye: Viva lo. Yahan kuch bhi save nahi hota. Jaise poochiye: {example}",
    howMicOn = "Bas mic dabaiye aur apni bhasha mein bolkar poochiye.",
    howMicOff = "Mic band hai, toh neeche ka sawal dabaiye.",
    exampleDefault = "Ohm's law kya hai?",
    newSession = "New session. ",
    plain = "Mic dabakar sawal poochiye.",
    plainMicOff = "Mic band hai, neeche ka sawal dabaiye.",
    noise = "Thoda shor aa raha hai, mic paas laakar phir se boliye.",
    vague = "Kaunsa topic? Ohm's Law, Photosynthesis, ya Pythagoras?",
    offlineLive = "Main offline hoon, isliye aaj ki tareekh, mausam, score ya news nahi bata sakta. " +
        "Padhai ka koi bhi sawal poochiye.",
    outOfSyllabus = "Yeh meri kitaabon mein nahi hai. Class 6 se 12 ki kisi bhi kitaab se poochiye.",
    micDenied = "Mic ki permission band hai. Phone ki Settings mein Apps, phir VaniGuru, " +
        "phir Permissions mein jaakar Microphone chalu kijiye. " +
        "Tab tak neeche diye gaye sawal dabakar dekh sakte hain.",
    followUpNotHeard = "Koi baat nahi, sun nahi paayi. Jab taiyaar ho, mic dabaiye.",
    vivaIntro = "Chaliye, {topic} ka viva shuru karte hain. {total} sawal honge.",
    vivaCorrect = "Bilkul sahi!",
    vivaIncorrect = "Chaliye saath mein dekhte hain: {answer}",
    ordinals = listOf("Pehla sawal.", "Doosra sawal.", "Teesra sawal.", "Chautha sawal.", "Paanchva sawal."),
    questionN = "Sawal {n}.",
    scoreAll = "Sab sahi! Bahut badhiya.",
    scoreSome = "{total} mein se {score} sahi. Jo chhoot gaye, unke jawab card par hain.",
    scoreNone = "Koi baat nahi, jawab card par hain. Ek baar chapter phir padhiye.",
    namePrefix = "{name}, ",
    askName = "Viva shuru karte hain! Aapka naam kya hai?",
    askNameAgain = "Naam phir se boliye, ya Skip dabaiye.",
    askClass = "Theek hai, {name}. Aap kaunsi class mein ho?",
    askClassNoName = "Aap kaunsi class mein ho?",
    askSubject = "Kaunsa subject?",
    askChapter = "Kaunsa chapter?",
    offerChapter = "{chapter} par viva karein?",
    chapterNotFound = "Yeh chapter nahi mila, list se chuniye.",
    chapterNoText = "Is chapter ka text mere paas nahi hai. List se chuniye.",
    classEmpty = "Is class ki kitaabein mere paas nahi hain. Doosri class chuniye.",
    vivaCancelled = "Theek hai, viva band.",
    okName = "Theek hai {name}.",
    ok = "Theek hai.",
    vivaGenerating = "{lead} {chapter}. {total} sawal aa rahe hain.",
    vivaNoQuestions = "Is chapter se abhi sawal nahi ban paaye. Doosra chapter chuniye.",
    vivaNeedsModel = "Iske liye AI model chahiye. Neeche ka topic chuniye.",
    teacherList = "Class se poochne ke liye {total} sawal.",
    answerWord = "Jawab",
    starterOhm = "Ohm's law kya hai?",
    starterPlants = "Paudhe khana kaise banate hain?",
    starterViva = "Viva lo",
    starterVillage = "Photosynthesis ko gaon ke example se kaise samjhau?",
    starterClassViva = "Class {grade} ke liye viva",
    askTheClassLead = "Class se poochiye:",
    subjects = mapOf("Mathematics" to "Maths"),
)
