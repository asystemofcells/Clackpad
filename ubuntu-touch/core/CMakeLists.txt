# The typing core: C++14, no Qt.
add_library(clackpad-core STATIC
    Autocorrect.cpp CasingRules.cpp ClipHistory.cpp ContractionPolicy.cpp Dictionary.cpp GlideDecoder.cpp
    LearnedWords.cpp Lexicon.cpp NgramModel.cpp Snippets.cpp Text.cpp TypingEngine.cpp)
target_include_directories(clackpad-core PUBLIC "${CMAKE_CURRENT_SOURCE_DIR}")
set_target_properties(clackpad-core PROPERTIES POSITION_INDEPENDENT_CODE ON)
target_compile_options(clackpad-core PRIVATE -Wall -Wextra)
