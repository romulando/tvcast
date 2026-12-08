package br.tvcast.receiver;

/** Armazenamento simples de texto (SharedPreferences no Android, arquivo no teste do PC). */
interface Store {
    String get(String key, String def);

    void put(String key, String value);
}
