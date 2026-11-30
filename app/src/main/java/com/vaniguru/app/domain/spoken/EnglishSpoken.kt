package com.vaniguru.app.domain.spoken

import com.vaniguru.app.domain.SpokenStrings

/** English: the English master from which the [MT] languages are written (§00.6.3). */
internal val EnglishSpoken = SpokenStrings(
    intro = "Hello! I'm VaniGuru, your offline AI tutor. Ask about any subject from classes 6 to 12 and I'll " +
        "answer from the NCERT books, with no internet needed. {how} Teachers can prepare lessons here too. " +
        "To practise, say: take a viva. Nothing you say is saved. Try asking: {example}",
    howMicOn = "Just tap the mic and ask in your own language.",
    howMicOff = "The mic is off, so tap a question below.",
    exampleDefault = "What is Ohm's law?",
    newSession = "New session. ",
    plain = "Tap the mic and ask a question.",
    plainMicOff = "The mic is off. Tap a question below.",
    noise = "There is some noise. Please bring the mic closer and say it again.",
    vague = "Which topic? Ohm's Law, Photosynthesis, or Pythagoras?",
    offlineLive = "I am offline, so I cannot tell today's date, the weather, scores or news. " +
        "Ask me any study question.",
    outOfSyllabus = "This is not in my books. Ask from any book of class 6 to 12.",
    micDenied = "Microphone permission is off. Open phone Settings, then Apps, then VaniGuru, " +
        "then Permissions, and turn on the Microphone. " +
        "Until then you can tap the questions below.",
    followUpNotHeard = "No problem, I couldn't hear you. When you're ready, tap the mic.",
    vivaIntro = "Let us start the viva on {topic}. There will be {total} questions.",
    vivaCorrect = "That is correct!",
    vivaIncorrect = "Let's look at it together: {answer}",
    ordinals = listOf("Question one.", "Question two.", "Question three.", "Question four.", "Question five."),
    questionN = "Question {n}.",
    scoreAll = "All right! Very good.",
    scoreSome = "{score} out of {total} right. The answers to the others are on the card.",
    scoreNone = "No problem, the answers are on the card. Read the chapter once more.",
    namePrefix = "{name}, ",
    askName = "Let's start the viva! What's your name?",
    askNameAgain = "Please say your name again, or tap Skip.",
    askClass = "Okay {name}, which class are you in?",
    askClassNoName = "Which class are you in?",
    askSubject = "Which subject?",
    askChapter = "Which chapter?",
    offerChapter = "A viva on {chapter}?",
    chapterNotFound = "I couldn't find that chapter. Please pick one from the list.",
    chapterNoText = "I don't have the text of that chapter. Please pick one from the list.",
    classEmpty = "I don't have the books for that class. Please pick another class.",
    vivaCancelled = "Okay, viva stopped.",
    okName = "Okay {name}.",
    ok = "Okay.",
    vivaGenerating = "{lead} {chapter}. {total} questions are coming.",
    vivaNoQuestions = "I couldn't make questions from this chapter just now. Please pick another chapter.",
    vivaNeedsModel = "This needs the AI model. Please pick a topic below.",
    teacherList = "{total} questions to ask the class.",
    answerWord = "Answer",
    starterOhm = "What is Ohm's law?",
    starterPlants = "How do plants make food?",
    starterViva = "Take a viva",
    starterVillage = "How do I explain photosynthesis with a village example?",
    starterClassViva = "A viva for class {grade}",
    askTheClassLead = "Ask the class:",
    subjects = mapOf("Mathematics" to "Maths"),
)
