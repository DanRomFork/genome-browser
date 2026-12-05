package genomebrowser.domain.catalog

final case class RefSequence(name: SequenceName, length: Long, aliases: List[SequenceName])
