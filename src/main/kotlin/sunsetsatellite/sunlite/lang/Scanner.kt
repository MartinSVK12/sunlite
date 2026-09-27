package sunsetsatellite.sunlite.lang

import sunsetsatellite.sunlite.lang.TokenType.*


class Scanner(private var source: String, val sunlite: Sunlite) {
    private val tokens: ArrayList<Token> = ArrayList()
    private var start = 0
    private var current = 0
    private var line = 1
    private var totalChars = 0
    private var lineStart = 0
    private var lineCurrent = 0

    var currentFile: String? = null

    companion object {
        val keywords: MutableMap<String, TokenType> = mutableMapOf()

        init {
            keywords["and"] = AND
            keywords["class"] = CLASS
            keywords["else"] = ELSE
            keywords["false"] = FALSE
            keywords["for"] = FOR
            keywords["func"] = FUN
            keywords["init"] = INIT
            keywords["if"] = IF
            keywords["nil"] = NIL
            keywords["or"] = OR
            //keywords["print"] = PRINT
            keywords["return"] = RETURN
            keywords["super"] = SUPER
            keywords["this"] = THIS
            keywords["true"] = TRUE
            keywords["var"] = VAR
            keywords["val"] = VAL
            keywords["while"] = WHILE
            keywords["break"] = BREAK
            keywords["continue"] = CONTINUE
            keywords["static"] = STATIC
            keywords["native"] = NATIVE
            keywords["interface"] = INTERFACE
            keywords["is"] = IS
            keywords["isnt"] = IS_NOT
            keywords["include"] = INCLUDE
            //keywords["dynamic"] = DYNAMIC
            keywords["Any"] = TYPE_ANY
            keywords["String"] = TYPE_STRING
            keywords["Byte"] = TYPE_BYTE
            keywords["Short"] = TYPE_SHORT
            keywords["Int"] = TYPE_INT
            keywords["Long"] = TYPE_LONG
            keywords["Float"] = TYPE_FLOAT
            keywords["Double"] = TYPE_DOUBLE
            //keywords["Number"] = TYPE_NUMBER
            keywords["Boolean"] = TYPE_BOOLEAN
            keywords["Function"] = TYPE_FUNCTION
            keywords["Array"] = TYPE_ARRAY
            keywords["Table"] = TYPE_TABLE
            keywords["Tuple"] = TYPE_TUPLE
            keywords["Generic"] = TYPE_GENERIC
            keywords["Class"] = TYPE_CLASS
            keywords["Nil"] = TYPE_NIL
            keywords["as"] = AS
            keywords["extends"] = EXTENDS
            keywords["implements"] = IMPLEMENTS
            keywords["try"] = TRY
            keywords["catch"] = CATCH
            keywords["throw"] = THROW
            keywords["in"] = IN
            keywords["foreach"] = FOREACH
            keywords["operator"] = OPERATOR
            keywords["override"] = OVERRIDE
            keywords["match"] = MATCH
            keywords["module"] = MODULE
            keywords["import"] = IMPORT
            keywords["from"] = FROM
            keywords["required"] = REQUIRED
            keywords["abstract"] = ABSTRACT
            keywords["enum"] = ENUM
            keywords["use"] = USE
        }
    }


    fun scanTokens(path: String?): List<Token> {
        currentFile = path

        while (!isAtEnd()) {
            // We are at the beginning of the next lexeme.
            start = current
            lineStart = lineCurrent
            scanToken()
        }

        tokens.add(Token(EOF, "", null, line, currentFile, Token.Position(-1, -1)))
        return tokens
    }

    private fun isAtEnd(): Boolean {
        return current >= source.length
    }

    private fun scanToken() {
        when (val c = advance()) {
            '(' -> addToken(LEFT_PAREN)
            ')' -> addToken(RIGHT_PAREN)
            '{' -> addToken(LEFT_BRACE)
            '}' -> addToken(RIGHT_BRACE)
            '[' -> addToken(LEFT_BRACKET)
            ']' -> addToken(RIGHT_BRACKET)
            ',' -> addToken(COMMA)
            '.' -> addToken(if (match('.')) DOT_DOT else DOT)
            '-' -> {
                if(peek() == '='){
                    advance()
                    addToken(MINUS_EQUAL)
                } else if(peek() == '-'){
                    advance()
                    addToken(MINUS_MINUS)
                } else {
                    addToken(MINUS)
                }

            }
            '+' -> {
                if(peek() == '='){
                    advance()
                    addToken(PLUS_EQUAL)
                } else if(peek() == '+'){
                    advance()
                    addToken(PLUS_PLUS)
                } else {
                    addToken(PLUS)
                }
            }
            ';' -> addToken(SEMICOLON)
            '*' -> addToken(STAR)
            ':' -> addToken(if (match(':')) COLON_COLON else COLON)
            '|' -> addToken(PIPE)
            '?' -> addToken(if (match('.')) QUESTION_DOT else if(match(':')) QUESTION_COLON else QUESTION)
            '!' -> addToken(if (match('=')) BANG_EQUAL else BANG)
            '=' -> addToken(if (match('=')) EQUAL_EQUAL else EQUAL)
            '<' -> addToken(if (match('=')) LESS_EQUAL else LESS)
            '>' -> addToken(if (match('=')) GREATER_EQUAL else GREATER)
            '@' -> addToken(AT)
            '%' -> addToken(PERCENT)
            '/' -> {
                if (match('/')) {
                    while (peek() != '\n' && !isAtEnd()) advance()
                } else if (match('*')) {
                    while (peek() != '*' && peekNext() != '/' && !isAtEnd()) advance()
                    if (!isAtEnd() && peek() == '*' && peekNext() == '/') advance(); advance()
                } else {
                    addToken(SLASH)
                }
            }

            ' ', '\r', '\t' -> {}
            '\n' -> {
                lineStart = 0
                lineCurrent = 0
                line++
            }

            '"' -> string()
            in '0'..'9' -> number()

            else -> {

                if (isAlpha(c)) {
                    identifier()
                    return
                }

                sunlite.error(line, "Unexpected character '$c'")
            }
        }
    }

    private fun match(expected: Char): Boolean {
        if (isAtEnd()) return false
        if (source[current] != expected) return false

        current++
        totalChars++
        lineCurrent++
        return true
    }

    private fun peek(): Char {
        if (isAtEnd()) return '\u0000'
        return source[current]
    }

    private fun peekNext(): Char {
        if (current + 1 >= source.length) return '\u0000'
        return source[current + 1]
    }


    private fun advance(): Char {
        totalChars++
        lineCurrent++
        return source[current++]
    }

    private fun addToken(type: TokenType) {
        addToken(type, null)
    }

    private fun addToken(type: TokenType, literal: Any?) {
        var text = source.substring(start, current)
	    var lit = literal
        if(type == IDENTIFIER && text.startsWith("std::")){
	        lit = text
            text = "sunlite::stdlib::"+text.removePrefix("std::")
        }
        tokens.add(Token(type, text, lit, line, currentFile, Token.Position(lineStart, lineCurrent)))
    }

    private fun string() {
        val sb = StringBuilder()
        while (peek() != '"' && !isAtEnd()) {
            if (peek() == '\n') line++

            // Escape sequences
            if (peek() == '\\') {
                advance()
                when (advance()) {
                    'n' -> sb.append('\n')
                    'r' -> sb.append('\r')
                    't' -> sb.append('\t')
                    '\\' -> sb.append('\\')
                    '"' -> sb.append('\"')
                    '0' -> sb.append('\u0000')
                    else -> {
                        sunlite.error(line, "Invalid escape sequence.")
                        return
                    }
                }
            }

            if(peek() == '\"') break

            if (peek() == '$' && peekNext() == '{') {
                addToken(STRING, sb.toString())
                advance()
                advance()

                tokens.add(Token(PLUS, "+", null, line, currentFile, Token.Position(lineStart, lineCurrent)))

                val isb = StringBuilder()
                while (peek() != '}' && !isAtEnd()) {
                    isb.append(advance())
                }

                val innerScanner = Scanner(isb.toString(), sunlite)
                val interpolatedTokens = innerScanner.scanTokens(currentFile).dropLast(1)
                tokens.addAll(interpolatedTokens)

                tokens.add(Token(PLUS, "+", null, line, currentFile, Token.Position(lineStart, lineCurrent)))

                if (isAtEnd()) {
                    sunlite.error(line, "Expected '}' after string interpolated expression.")
                    return
                }
                advance()
	            if(peek() == '\"'){
		            tokens.add(Token(STRING, "", "", line, currentFile, Token.Position(lineStart, lineCurrent)))
		            sb.clear()
		            sb.append(peek())
		            advance()
		            return
	            }
                sb.clear()
            }

            sb.append(peek())
            advance()
        }

        if (isAtEnd()) {
            sunlite.error(line, "Unterminated string.")
            return
        }

        // The closing ".
        advance()

        // Trim the surrounding quotes.
        addToken(STRING, sb.toString())
    }

    private fun number() {
        var decimal: Boolean = false
        while (peek() in '0'..'9') advance()

        // Look for a fractional part.
        if (peek() == '.' && peekNext() in '0'..'9') {
            // Consume the "."
            advance()
            decimal = true

            while (peek() in '0'..'9') advance()
        }

        var numericType: TokenType = INT
        var specifier: Boolean = false

        when (peek()) {
            'f', 'F' -> {
                numericType = FLOAT
                advance()
                specifier = true
            }

            'l', 'L' -> {
                numericType = LONG
                advance()
                specifier = true
            }

            'd', 'D' -> {
                numericType = DOUBLE
                advance()
                specifier = true
            }

            's', 'S' -> {
                numericType = SHORT
                advance()
                specifier = true
            }

            'b', 'B' -> {
                numericType = BYTE
                advance()
                specifier = true
            }
        }

        if (decimal && numericType == INT) numericType = DOUBLE

        val numberEnd = if (specifier) current - 1 else current

        try {
            when (numericType) {
                FLOAT -> addToken(numericType, source.substring(start, numberEnd).toFloat())
                DOUBLE -> addToken(numericType, source.substring(start, numberEnd).toDouble())
                LONG -> addToken(numericType, source.substring(start, numberEnd).toLong())
                INT -> addToken(numericType, source.substring(start, numberEnd).toInt())
                SHORT -> addToken(numericType, source.substring(start, numberEnd).toShort())
                BYTE -> addToken(numericType, source.substring(start, numberEnd).toByte())
                else -> {}
            }
        } catch (e: NumberFormatException) {
            if (e.message?.contains("Value out of range.") == true || ((numericType == INT || numericType == LONG) && e.message?.contains(
                    "For input string"
                ) == true)
            ) {
                sunlite.error(line, "Number out of range for type '${numericType.name.lowercase()}'.", currentFile)
            } else {
                throw e
            }
        }

    }

    private fun identifier() {
        while (isAlphaNumeric(peek())){
            if(peek() == ':' && peekNext() == ':'){
                advance()
            }
            else if(peek() == ':' && peekNext() != ':') {
                break
            }
            advance()
        }


        val text = source.substring(start, current)
        var type = keywords[text]
        if (type == null) type = IDENTIFIER
        addToken(type)

    }

    private fun isAlpha(c: Char): Boolean {
        return (c in 'a'..'z') ||
                (c in 'A'..'Z') || c == '_'
    }

    private fun isAlphaNumeric(c: Char): Boolean {
        return isAlpha(c) || c in '0'..'9' || c == ':'
    }


}