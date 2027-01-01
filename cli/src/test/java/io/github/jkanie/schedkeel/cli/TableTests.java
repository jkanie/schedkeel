package io.github.jkanie.schedkeel.cli;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class TableTests {

    @Test
    void padsEachColumnToItsWidestCell() {
        String out = new Table("NAME", "ON")
                .row("nightly-report", true)
                .row("a", null)
                .render("none");
        assertThat(out).isEqualTo("""
                NAME            ON
                nightly-report  true
                a               -""");
    }

    @Test
    void padsWideAndCombiningCharactersToTheColumnsTheyTake() {
        // 夜間レポート is 6 characters in 12 columns, café with a combining accent 5 characters in 4, 🚀 2 UTF-16
        // units in 2 columns. Each ON value starts in the same column.
        String out = new Table("NAME", "ON")
                .row("夜間レポート", true)
                .row("cafe\u0301", false)
                .row("🚀 deploy", true)
                .row("a", null)
                .render("none");
        assertThat(out).isEqualTo("""
                NAME          ON
                夜間レポート  true
                cafe\u0301          false
                🚀 deploy     true
                a             -""");
    }

    @Test
    void printsTheEmptyMessageWhenThereAreNoRows() {
        assertThat(new Table("A").render("nothing here")).isEqualTo("nothing here");
    }

    @Test
    void writesCsvWithQuotesOnlyWhereACellNeedsThem() {
        String out = new Table("NAME", "CRON", "PAYLOAD")
                .row("ping", "0 * * * * *", null)
                .row("say \"hi\"", "0 0 2 * * *", "a,b\nc")
                .row("-", "", "x")
                .csv();
        assertThat(out)
                .isEqualTo("NAME,CRON,PAYLOAD\n"
                        + "ping,0 * * * * *,\n"
                        + "\"say \"\"hi\"\"\",0 0 2 * * *,\"a,b\nc\"\n"
                        + "'-,,x");
    }

    @Test
    void putsAQuoteMarkBeforeACellThatASpreadsheetWouldReadAsAFormula() {
        String out = new Table("NAME", "TARGET")
                .row("log-job", "=HYPERLINK(\"https://example.org\",\"x\")")
                .row("a", "+1")
                .row("b", "@SUM(1)")
                .row("c", "\uFF1D1+1")
                .row("d", "\tx")
                .row("e", "a=b")
                .csv();
        assertThat(out)
                .isEqualTo("NAME,TARGET\n"
                        + "log-job,\"'=HYPERLINK(\"\"https://example.org\"\",\"\"x\"\")\"\n"
                        + "a,'+1\n"
                        + "b,'@SUM(1)\n"
                        + "c,'\uFF1D1+1\n"
                        + "d,'\tx\n"
                        + "e,a=b");
    }

    @Test
    void escapesTerminalControlsInTheTableButNotInTheCsv() {
        Table table = new Table("NAME", "TARGET").row("log-job", "a\u001b[31mb\u202ec");
        assertThat(table.render("none")).isEqualTo("NAME     TARGET\nlog-job  a\\u001B[31mb\\u202Ec");
        assertThat(table.csv()).isEqualTo("NAME,TARGET\nlog-job,a\u001b[31mb\u202ec");
    }

    @Test
    void writesOnlyTheCsvHeaderWhenThereAreNoRows() {
        assertThat(new Table("ID", "JOB").csv()).isEqualTo("ID,JOB");
    }

    @Test
    void refusesARowOfTheWrongWidth() {
        assertThatThrownBy(() -> new Table("A", "B").row("only one")).isInstanceOf(IllegalArgumentException.class);
    }
}
