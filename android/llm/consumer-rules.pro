# JNI: libluna_llm.so binds these by name (Java_app_luna_chess_llm_LlamaNative_*) and calls TokenSink.onToken([B)V.
-keep class app.luna.chess.llm.LlamaNative { *; }
-keep interface app.luna.chess.llm.TokenSink { *; }
