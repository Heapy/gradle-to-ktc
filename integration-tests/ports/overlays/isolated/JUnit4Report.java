import java.nio.file.Files;
import java.nio.file.Path;
import javax.xml.stream.XMLOutputFactory;
import javax.xml.stream.XMLStreamWriter;
import org.junit.runner.Description;
import org.junit.runner.JUnitCore;
import org.junit.runner.Result;
import org.junit.runner.notification.Failure;
import org.junit.runner.notification.RunListener;

/** Re-run every discovered JUnit 4 class without a JUnit Platform engine on the classpath. */
public class JUnit4Report extends RunListener {
    private final XMLStreamWriter xml;
    private int count;

    JUnit4Report(XMLStreamWriter xml) { this.xml = xml; }

    @Override public void testStarted(Description d) throws Exception {
        xml.writeStartElement("testcase");
        xml.writeAttribute("classname", d.getClassName());
        xml.writeAttribute("name", d.getMethodName());
        count++;
    }

    @Override public void testFailure(Failure f) throws Exception {
        xml.writeStartElement("failure");
        xml.writeCharacters(f.getTrace());
        xml.writeEndElement();
        System.err.println(f.getTrace());
    }

    @Override public void testAssumptionFailure(Failure f) {
        try {
            xml.writeEmptyElement("skipped");
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    @Override public void testIgnored(Description d) throws Exception {
        testStarted(d);
        xml.writeEmptyElement("skipped");
        testFinished(d);
    }

    @Override public void testFinished(Description d) throws Exception { xml.writeEndElement(); }

    public static void main(String[] args) throws Exception {
        Class<?>[] classes = new Class<?>[args.length - 1];
        for (int i = 0; i < classes.length; i++) classes[i] = Class.forName(args[i + 1]);
        Result result;
        try (var stream = Files.newOutputStream(Path.of(args[0]))) {
            var xml = XMLOutputFactory.newFactory().createXMLStreamWriter(stream);
            xml.writeStartElement("testsuite");
            var core = new JUnitCore();
            var report = new JUnit4Report(xml);
            core.addListener(report);
            result = core.run(classes);
            xml.writeEndElement();
            xml.close();
            if (report.count == 0 || report.count != result.getRunCount() + result.getIgnoreCount())
                throw new IllegalStateException("Incomplete JUnit 4 report");
            System.out.printf("%d cases, %d failures%n", report.count, result.getFailureCount());
        }
        if (!result.wasSuccessful()) System.exit(1);
    }
}
