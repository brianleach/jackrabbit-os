# Product rules are added only with the behavior that requires them.

# Spike only: ElevenLabs voice (LiveKit-based SDK). Conservative keeps while the
# spike is unshrunk; narrow or delete these when the spike is resolved.
-keep class io.elevenlabs.** { *; }
-keep class io.livekit.** { *; }
-dontwarn io.elevenlabs.**
-dontwarn io.livekit.**
