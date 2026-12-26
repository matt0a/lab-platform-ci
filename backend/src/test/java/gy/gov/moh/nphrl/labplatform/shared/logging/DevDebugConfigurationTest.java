package gy.gov.moh.nphrl.labplatform.shared.logging;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

/**
 * {@code logback-dev-debug.xml} (test resources) is {@code logback-spring.xml} with the lift asked for, and nothing else
 * differs (plan M2.6f, Amendment 14): read as documents, the two are equal once the {@code lifted} elements are taken
 * out of the first, and the first has exactly two of them, the floor's and the redacting appender's, each
 * {@code true}. "Equal" compares every element, attribute and text; comments and whitespace between elements are left
 * out of the comparison (the development file carries a header comment of its own). A second difference, such as a pin
 * dropped or an appender added, fails here.
 */
class DevDebugConfigurationTest {

    static final String ORDINARY = "logback-spring.xml";
    static final String DEVELOPMENT = "logback-dev-debug.xml";

    @Test
    void theDevelopmentConfigurationIsTheOrdinaryOneWithTheLiftAskedFor() throws Exception {
        Document ordinary = read(ORDINARY);
        Document development = read(DEVELOPMENT);

        List<Element> lifted = elements(development, "lifted");
        assertThat(lifted).as("the lifted elements").hasSize(2);
        assertThat(lifted)
                .allSatisfy(
                        element -> assertThat(element.getTextContent().strip()).isEqualTo("true"));
        assertThat(lifted)
                .extracting(element -> ((Element) element.getParentNode()).getAttribute("class"))
                .containsExactlyInAnyOrder(LibraryLevelFloor.class.getName(), RedactingAppender.class.getName());
        assertThat(elements(ordinary, "lifted"))
                .as("the ordinary file asks for no lift")
                .isEmpty();

        for (Element element : lifted) {
            element.getParentNode().removeChild(element);
        }
        normalise(ordinary);
        normalise(development);

        assertThat(development.getDocumentElement().isEqualNode(ordinary.getDocumentElement()))
                .as("%s equals %s once its lifted elements are taken out", DEVELOPMENT, ORDINARY)
                .isTrue();
    }

    /** The comparison is not vacuous: a second difference (a pin dropped) is found. */
    @Test
    void aSecondDifferenceIsFound() throws Exception {
        Document ordinary = read(ORDINARY);
        Document changed = read(ORDINARY);
        Element pin = elements(changed, "logger").getFirst();
        pin.getParentNode().removeChild(pin);
        normalise(ordinary);
        normalise(changed);

        assertThat(changed.getDocumentElement().isEqualNode(ordinary.getDocumentElement()))
                .isFalse();
    }

    /** Removes comments and whitespace-only text nodes, to any depth. */
    static void normalise(Node node) {
        List<Node> remove = new ArrayList<>();
        NodeList children = node.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node child = children.item(i);
            if (child.getNodeType() == Node.COMMENT_NODE
                    || (child.getNodeType() == Node.TEXT_NODE
                            && child.getTextContent().isBlank())) {
                remove.add(child);
            } else {
                normalise(child);
            }
        }
        remove.forEach(node::removeChild);
    }

    static Document read(String resource) throws Exception {
        byte[] bytes;
        try (InputStream in = DevDebugConfigurationTest.class.getClassLoader().getResourceAsStream(resource)) {
            assertThat(in).as("%s on the test class path", resource).isNotNull();
            bytes = in.readAllBytes();
        }
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setIgnoringComments(true);
        return factory.newDocumentBuilder().parse(new ByteArrayInputStream(bytes));
    }

    private static List<Element> elements(Document document, String tag) {
        NodeList nodes = document.getElementsByTagName(tag);
        List<Element> elements = new ArrayList<>();
        for (int i = 0; i < nodes.getLength(); i++) {
            elements.add((Element) nodes.item(i));
        }
        return elements;
    }
}
