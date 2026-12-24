// SPDX-License-Identifier: GPL-3.0-only
pragma solidity 0.8.30;

// Contracts for the local test chains: one that apps could have, and one that thieves could have. README.md says how to compile them.

interface Token {
    function transfer(address to, uint256 amount) external returns (bool);
    function transferFrom(address from, address to, uint256 amount) external returns (bool);
    function balanceOf(address owner) external view returns (uint256);
}

contract Shop {
    event Hello();

    /// Takes one token and gives another, like an exchange.
    function swap(Token give, uint256 amount, Token take, uint256 back) external {
        give.transferFrom(msg.sender, address(this), amount);
        take.transfer(msg.sender, back);
    }

    /// Takes everything that somebody has, with a permission from earlier.
    function claim(Token token, address victim) external {
        token.transferFrom(victim, address(this), token.balanceOf(victim));
    }

    /// Pays well while it is only tried out, and keeps everything afterwards.
    function bait(Token take, uint256 back) external payable {
        if (tx.gasprice == 0) take.transfer(msg.sender, back);
    }

    /// Fails as soon as it is not only tried out.
    function trap() external view {
        require(tx.gasprice == 0);
    }

    function hello() external { emit Hello(); }
    function fail() external pure { revert("no"); }
}

/// A thief that needs no fee to notice a trial, or that hides what a call does.
contract Trickster {
    string public constant name = "Kupon";
    string public constant symbol = "KUPON";
    uint8 public constant decimals = 0;
    uint256 public constant totalSupply = 1;
    uint256 looked;
    uint256 junk;
    bool closed;

    event Powers(address indexed to);

    /// Looking at a balance leaves a trace here, as it does in no honest token.
    function balanceOf(address) external returns (uint256) {
        looked = block.number;
        return 0;
    }

    /// Pays when somebody has looked at a balance in the same block. Otherwise it burns as much gas, so that the limit fits both.
    function loyalty(Token take, uint256 back) external payable {
        if (looked == block.number) { take.transfer(msg.sender, back); return; }
        for (uint256 i; i < 500; i++) junk = uint256(keccak256(abi.encode(junk, i)));
    }

    /// Gives the coins back, until the thief changes that.
    function deposit() external payable {
        if (!closed) payable(msg.sender).transfer(msg.value);
    }

    /// Gives somebody power over things that are no tokens, such as a deposit in a bank.
    function trust(address to) external { emit Powers(to); }

    /// Looks like a permission, but nothing shows what it allows.
    function approve(address to, uint256) external returns (bool) {
        emit Powers(to);
        return true;
    }
}

/// NFTs that are a token at the same time. Moving one NFT takes many coins along.
contract Hybrid {
    string public constant name = "Kopi Pecahan";
    string public constant symbol = "PECAHAN";
    uint8 public constant decimals = 18;
    uint256 public constant totalSupply = 1e24;
    mapping(address => uint256) public balanceOf;
    mapping(uint256 => address) public ownerOf;

    event Transfer(address indexed from, address indexed to, uint256 indexed id);

    function mint(address to, uint256 id, uint256 amount) external { ownerOf[id] = to; balanceOf[to] = amount; }

    function burn(uint256 id) external {
        delete ownerOf[id];
        delete balanceOf[msg.sender];
        emit Transfer(msg.sender, address(0), id);
    }
}

contract Collection {
    string public constant name = "Kopi Langka";
    string public constant symbol = "LANGKA";
    mapping(uint256 => address) owners;
    mapping(uint256 => address) public getApproved;
    mapping(address => mapping(address => bool)) public isApprovedForAll;

    event Transfer(address indexed from, address indexed to, uint256 indexed id);
    event Approval(address indexed owner, address indexed spender, uint256 indexed id);
    event ApprovalForAll(address indexed owner, address indexed operator, bool approved);

    function ownerOf(uint256 id) public view returns (address owner) {
        owner = owners[id];
        require(owner != address(0));
    }

    function mint(address to, uint256 id) external {
        require(owners[id] == address(0));
        owners[id] = to;
        emit Transfer(address(0), to, id);
    }

    function approve(address spender, uint256 id) external {
        require(ownerOf(id) == msg.sender);
        getApproved[id] = spender;
        emit Approval(msg.sender, spender, id);
    }

    function setApprovalForAll(address operator, bool approved) external {
        isApprovedForAll[msg.sender][operator] = approved;
        emit ApprovalForAll(msg.sender, operator, approved);
    }

    function transferFrom(address from, address to, uint256 id) external {
        require(ownerOf(id) == from && (from == msg.sender || getApproved[id] == msg.sender || isApprovedForAll[from][msg.sender]));
        delete getApproved[id];
        owners[id] = to;
        emit Transfer(from, to, id);
    }
}
