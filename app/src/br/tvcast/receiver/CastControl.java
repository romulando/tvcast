package br.tvcast.receiver;

import java.util.List;

/**
 * Comandos que chegam do app do YouTube (via {@link Lounge}). Pode ser chamado de qualquer thread;
 * a implementação do Android repassa tudo para a thread principal.
 */
interface CastControl {
    void castPlay(String videoId, double startSec, String listId, List<String> videoIds, int index);

    void castUpdatePlaylist(String listId, List<String> videoIds, int index);

    void castPause();

    void castResume();

    void castSeek(double sec);

    void castStop();

    void castNext();

    void castPrevious();

    void castSetVolume(int volume, boolean muted);

    int castGetVolume();

    boolean castIsMuted();

    void castSenderConnected(String name);

    void castCodeChanged(String code);
}
