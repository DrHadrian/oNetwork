package de.drhadrian.oNetwork.api.config;

/**
 * An invalid config value.
 *
 * @param file   file name relative to the plugin folder
 * @param path   the key ({@code targets[1].server})
 * @param value  what the file says, as text ({@code <missing>} if absent)
 * @param reason what is wrong ("must be 1 to 60")
 * @param used   the value used instead, as text
 */
public record ConfigProblem(String file, String path, String value, String reason, String used) {

    /** One English line for the console and the status command. */
    public String describe() {
        return this.file + ": " + this.path + " = " + this.value + " " + this.reason + ", using " + this.used;
    }
}
