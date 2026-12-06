package genomebrowser.domain.comments

import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension
import org.commonmark.ext.gfm.tables.{TableCell, TableRow, TablesExtension}
import org.commonmark.ext.task.list.items.TaskListItemsExtension
import org.commonmark.node.*
import org.commonmark.parser.Parser

import scala.jdk.CollectionConverters.*

object MarkdownText {
  private val parser = Parser
    .builder()
    .extensions(List(TablesExtension.create(), StrikethroughExtension.create(), TaskListItemsExtension.create()).asJava)
    .build()

  /** The text a reader sees for a GFM body (raw HTML is literal text), with block boundaries as `\n`. */
  def plain(markdown: String): String = {
    val out = new java.lang.StringBuilder
    parser.parse(markdown).accept(new Stripper(out))
    out.toString
  }

  private final class Stripper(out: java.lang.StringBuilder) extends AbstractVisitor {
    override def visit(t: Text): Unit = { out.append(t.getLiteral); () }
    override def visit(c: Code): Unit = { out.append(c.getLiteral); () }
    override def visit(h: HtmlInline): Unit = { out.append(h.getLiteral); () }
    override def visit(b: FencedCodeBlock): Unit = { out.append(b.getLiteral).append('\n'); () }
    override def visit(b: IndentedCodeBlock): Unit = { out.append(b.getLiteral).append('\n'); () }
    override def visit(h: HtmlBlock): Unit = { out.append(h.getLiteral).append('\n'); () }
    override def visit(b: SoftLineBreak): Unit = { out.append('\n'); () }
    override def visit(b: HardLineBreak): Unit = { out.append('\n'); () }
    override def visit(p: Paragraph): Unit = { visitChildren(p); out.append('\n'); () }
    override def visit(h: Heading): Unit = { visitChildren(h); out.append('\n'); () }
    override def visit(o: OrderedList): Unit = {
      val start = Option(o.getMarkerStartNumber).fold(1)(_.intValue)
      Iterator
        .iterate(Option(o.getFirstChild))(_.flatMap(n => Option(n.getNext)))
        .takeWhile(_.isDefined)
        .flatten
        .zipWithIndex
        .foreach {
          case (li: ListItem, index) => item(li, Some(start + index))
          case (other, _)            => other.accept(this)
        }
    }
    override def visit(i: ListItem): Unit = item(i, None)

    private def item(i: ListItem, number: Option[Int]): Unit = {
      number.foreach(n => out.append(n).append(". "))
      visitChildren(i)
      out.append('\n')
      ()
    }
    override def visit(c: CustomNode): Unit = c match {
      case cell: TableCell => visitChildren(cell); out.append(' '); ()
      case row: TableRow   => visitChildren(row); out.append('\n'); ()
      case other           => visitChildren(other)
    }
  }
}
