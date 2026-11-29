"""Markdown links and prose lines, using CommonMark with GFM tables."""

from collections.abc import Iterator

from markdown_it import MarkdownIt
from markdown_it.rules_block.lheading import lheading
from markdown_it.rules_block.paragraph import paragraph
from markdown_it.rules_inline.backticks import backtick
from markdown_it.rules_inline.image import image
from markdown_it.token import Token


def _capture_range(rule, token_type):
    """Record offsets without changing the parser's recognition or precedence."""
    def capture(state, silent):
        start, count = state.pos, len(state.tokens)
        matched = rule(state, silent)
        if matched and not silent:
            for token in state.tokens[count:]:
                if token.type == token_type:
                    token.meta["source_range"] = (start, state.pos)
        return matched

    return capture


def _preserve_first_line(rule):
    """Account for leading Unicode whitespace removed by the official rule."""
    def parse(state, start_line, end_line, silent):
        count, indent = len(state.tokens), state.blkIndent
        matched = rule(state, start_line, end_line, silent)
        if matched and not silent:
            for token in state.tokens[count:]:
                if token.type == "inline" and token.map is not None:
                    source = state.getLines(*token.map, indent, False)
                    leading = source[:len(source) - len(source.lstrip())]
                    token.meta["first_line"] = token.map[0] + leading.count("\n")
        return matched

    return parse


_PARSER = MarkdownIt("commonmark").enable("table")
_PARSER.block.ruler.at("paragraph", _preserve_first_line(paragraph))
_PARSER.block.ruler.at("lheading", _preserve_first_line(lheading))
_PARSER.inline.ruler.at("backticks", _capture_range(backtick, "code_inline"))
_PARSER.inline.ruler.at("image", _capture_range(image, "image"))


def _walk(tokens: list[Token]) -> Iterator[Token]:
    for token in tokens:
        yield token
        yield from _walk(token.children or [])


def markdown_links(text: str) -> Iterator[str]:
    """Yield parsed link and image destinations, including reference links."""
    for token in _walk(_PARSER.parse(text)):
        attribute = {"link_open": "href", "image": "src"}.get(token.type)
        if attribute is not None:
            target = token.attrGet(attribute)
            if target is not None:
                yield target


def _code_ranges(tokens: list[Token], offset: int = 0) -> Iterator[tuple[int, int]]:
    for token in tokens:
        if token.type == "code_inline":
            start, end = token.meta["source_range"]
            # Keep delimiters so spacing around code still gets checked.
            yield offset + start + len(token.markup), offset + end - len(token.markup)
        elif token.type == "image":
            # The official image rule parses its alt text in a new inline state.
            start, _ = token.meta["source_range"]
            yield from _code_ranges(token.children or [], offset + start + 2)


def markdown_prose_lines(text: str) -> Iterator[tuple[int, str]]:
    """Yield non-code inline source with original, one-based line numbers."""
    for token in _PARSER.parse(text):
        if token.type != "inline":
            continue
        assert token.map is not None
        content = list(token.content)
        for start, end in _code_ranges(token.children or []):
            for position in range(start, end):
                if content[position] != "\n":
                    content[position] = "\0"
        for offset, line in enumerate("".join(content).split("\n")):
            yield token.meta.get("first_line", token.map[0]) + offset + 1, line
